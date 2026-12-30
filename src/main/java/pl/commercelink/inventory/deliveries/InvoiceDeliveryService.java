package pl.commercelink.inventory.deliveries;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import pl.commercelink.documents.Document;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.inventory.supplier.SupplierLabels;
import pl.commercelink.invoicing.InvoicingProviderFactory;
import pl.commercelink.invoicing.api.BillingParty;
import pl.commercelink.invoicing.api.Invoice;
import pl.commercelink.invoicing.api.InvoiceDirection;
import pl.commercelink.invoicing.api.InvoicingProvider;
import pl.commercelink.stores.IntegrationType;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoreSupplierConnection;
import pl.commercelink.stores.StoresRepository;
import pl.commercelink.web.dtos.DeliveryCreationForm;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.trimToNull;
import static pl.commercelink.taxonomy.UnifiedProductIdentifiers.unifyEan;

/**
 * "Utwórz dostawę z faktury": a delivery ordered outside the system, recorded from the supplier's pro-forma in the
 * store's invoicing system. The invoice gives the quantities and prices; which product a line is comes from the
 * operator, because the supplier's names and codes cannot be relied on.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InvoiceDeliveryService {

    private final StoresRepository storesRepository;
    private final InvoicingProviderFactory invoicingProviderFactory;
    private final DeliveriesPlanningService deliveriesPlanningService;
    private final DeliveryCreationService deliveryCreationService;
    private final DeliveriesRepository deliveriesRepository;
    private final CounterpartyShortcuts counterpartyShortcuts;

    /** False also when the store's invoicing adapter is not installed: there is nothing to read the invoice with. */
    public boolean isAvailable(String storeId) {
        return provider(storeId).isPresent();
    }

    public Optional<Invoice> findInvoice(String storeId, String invoiceId) {
        if (isBlank(invoiceId)) {
            return Optional.empty();
        }
        return provider(storeId).map(provider -> provider.fetchInvoiceById(invoiceId.trim(), InvoiceDirection.Purchase));
    }

    public List<Invoice> findInvoicesByOrderNumber(String storeId, String orderNumber) {
        if (isBlank(orderNumber)) {
            return List.of();
        }
        return provider(storeId)
                .map(provider -> provider.fetchInvoicesByOrderId(orderNumber.trim(), InvoiceDirection.Purchase))
                .orElse(List.of());
    }

    private Optional<InvoicingProvider> provider(String storeId) {
        Store store = storesRepository.findById(storeId);
        if (store == null || !store.hasIntegration(IntegrationType.INVOICING_PROVIDER)) {
            return Optional.empty();
        }
        return Optional.ofNullable(invoicingProviderFactory.get(store));
    }

    /**
     * The store's supplier the invoice's seller is, when exactly one enabled connection answers it: by the seller's
     * shortcut in the invoicing system (what a delivery of that connection is looked up under), else by the seller's
     * name being the connection's label. Only a suggestion for the panel; the operator chooses.
     */
    public Optional<String> suggestedSupplier(String storeId, Invoice invoice) {
        Store store = storesRepository.findById(storeId);
        BillingParty seller = invoice.seller();
        if (store == null || seller == null) {
            return Optional.empty();
        }
        List<StoreSupplierConnection> enabled = store.getSupplierConnections().stream()
                .filter(StoreSupplierConnection::isEnabled).toList();
        String shortcut = shortcutOf(storeId, seller);
        Optional<String> byShortcut = onlyOne(enabled, shortcut, counterpartyShortcuts::ofConnection);
        return byShortcut.isPresent() ? byShortcut : onlyOne(enabled, trimToNull(seller.company()), SupplierLabels::labelOf);
    }

    private static Optional<String> onlyOne(List<StoreSupplierConnection> connections, String wanted,
                                            Function<StoreSupplierConnection, String> text) {
        if (wanted == null) {
            return Optional.empty();
        }
        List<String> matching = connections.stream()
                .filter(connection -> wanted.equalsIgnoreCase(trimToNull(text.apply(connection))))
                .map(StoreSupplierConnection::getSupplierName).toList();
        return matching.size() == 1 ? Optional.of(matching.getFirst()) : Optional.empty();
    }

    private String shortcutOf(String storeId, BillingParty seller) {
        if (seller.hasShortcut()) {
            return seller.shortcut().trim();
        }
        if (isBlank(seller.id())) {
            return null;
        }
        try {
            BillingParty party = provider(storeId).map(provider -> provider.fetchBillingPartyById(seller.id())).orElse(null);
            return party == null ? null : trimToNull(party.shortcut());
        } catch (RuntimeException e) {
            log.warn("Seller of a purchase invoice could not be read, no supplier suggested: store={}", storeId, e);
            return null;
        }
    }

    /**
     * The delivery this invoice already belongs to, created from it or linked by hand: it is opened instead of making
     * a second one for the same goods.
     */
    public Optional<String> deliveryHolding(String storeId, String invoiceId) {
        return deliveriesRepository.findByInvoiceId(storeId, invoiceId).map(Delivery::getDeliveryId);
    }

    /** The supplier's newest delivery under this order number: the same goods, or another part of the same order. */
    public Optional<Delivery> deliveryWithOrderNumber(String storeId, String provider, String orderNumber) {
        return deliveriesRepository.findNewestByOrderNumber(storeId, provider, orderNumber);
    }

    /** Pieces waiting for orders in allocation at the supplier, by unified EAN: what a line of that product covers first. */
    public Map<String, Integer> waitingForOrders(String storeId, String provider) {
        Map<String, Integer> waiting = new HashMap<>();
        for (DeliveryItem item : waitingAt(storeId, provider)) {
            int qty = item.getOrderAllocations().stream().mapToInt(Allocation::getQty).sum();
            if (qty > 0) {
                waiting.merge(unifyEan(item.getEan()), qty, Integer::sum);
            }
        }
        return waiting;
    }

    public String create(String storeId, InvoiceDeliveryRequest request) {
        DeliveryCreationForm form = new DeliveryCreationForm();
        form.setStoreId(storeId);
        form.setProvider(request.provider());
        form.setExternalDeliveryId(request.externalDeliveryId());
        form.setEstimatedDeliveryAt(request.estimatedDeliveryAt());
        form.setTax(request.tax());
        form.setPaymentTerms(request.paymentTerms());
        form.setShippingCost(request.shippingCost());
        form.setPaymentCost(request.paymentCost());
        form.setItems(InvoiceDeliveryItems.of(request.lines(), waitingAt(storeId, request.provider())));

        Invoice invoice = request.invoice();
        // A pro-forma, never a VAT invoice: a VAT invoice marks the delivery invoiced, and the real invoice, which
        // comes after the goods, would then never be looked for.
        return deliveryCreationService.run(storeId, form, delivery -> delivery.addDocument(
                new Document(invoice.id(), invoice.number(), invoice.viewUrl(), DocumentType.Proforma)));
    }

    private List<DeliveryItem> waitingAt(String storeId, String provider) {
        Delivery planned = deliveriesPlanningService.run(storeId, provider);
        return planned == null ? List.of() : planned.getItems();
    }
}
