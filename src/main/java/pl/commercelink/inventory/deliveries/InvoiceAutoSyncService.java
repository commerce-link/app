package pl.commercelink.inventory.deliveries;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import pl.commercelink.invoicing.InvoicingProviderFactory;
import pl.commercelink.invoicing.api.Invoice;
import pl.commercelink.invoicing.api.InvoiceDirection;
import pl.commercelink.invoicing.api.InvoicingProvider;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;
import pl.commercelink.web.dtos.InvoiceSyncPreview;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Does for every delivery without a purchase invoice, received or still on its way, what the operator does on its page: "Połącz" by the
 * supplier's order number, "Synchronizuj", save. Unlike the operator it takes only the invoices still awaiting
 * approval. Only a perfect match ({@link InvoiceSyncPreview#isPerfectMatch()}) is saved; any other delivery is left exactly as it was,
 * not even linked.
 */
@Slf4j
@Service
public class InvoiceAutoSyncService {

    // every delivery costs a few calls to the invoicing system and the load balancer cuts a long request off
    static final Duration BUDGET = Duration.ofSeconds(20);

    private enum Outcome { SYNCED, SYNCED_INVOICE_NOT_APPROVED, NO_INVOICE, SEVERAL_INVOICES, NEEDS_REVIEW }

    private final StoresRepository storesRepository;
    private final InvoicingProviderFactory invoicingProviderFactory;
    private final DeliveriesRepository deliveriesRepository;
    private final PerfectMatchInvoiceSync perfectMatchInvoiceSync;
    private final Clock clock;

    @Autowired
    public InvoiceAutoSyncService(StoresRepository storesRepository, InvoicingProviderFactory invoicingProviderFactory,
                                  DeliveriesRepository deliveriesRepository,
                                  PerfectMatchInvoiceSync perfectMatchInvoiceSync) {
        this(storesRepository, invoicingProviderFactory, deliveriesRepository, perfectMatchInvoiceSync, Clock.systemUTC());
    }

    InvoiceAutoSyncService(StoresRepository storesRepository, InvoicingProviderFactory invoicingProviderFactory,
                           DeliveriesRepository deliveriesRepository,
                           PerfectMatchInvoiceSync perfectMatchInvoiceSync, Clock clock) {
        this.storesRepository = storesRepository;
        this.invoicingProviderFactory = invoicingProviderFactory;
        this.deliveriesRepository = deliveriesRepository;
        this.perfectMatchInvoiceSync = perfectMatchInvoiceSync;
        this.clock = clock;
    }

    /**
     * @param continueAfter the place in the backlog the previous run stopped at ({@link #placeOf}). The deliveries it
     *                      left unchanged stay in the backlog, so without it every run would spend its time on the
     *                      same first ones.
     */
    public InvoiceAutoSyncResult run(String storeId, String continueAfter) {
        Store store = storesRepository.findById(storeId);
        InvoicingProvider provider = store == null ? null : invoicingProviderFactory.get(store);
        if (provider == null) {
            return InvoiceAutoSyncResult.notConfigured();
        }

        List<Delivery> backlog = Stream.concat(
                        deliveriesRepository.findToSettle(storeId).stream(),
                        deliveriesRepository.findInTransit(storeId).stream().filter(Delivery::isMissingInvoice))
                .filter(delivery -> StringUtils.isBlank(continueAfter) || placeOf(delivery).compareTo(continueAfter) > 0)
                .sorted(Comparator.comparing(InvoiceAutoSyncService::placeOf))
                .toList();

        List<String> synced = new ArrayList<>();
        List<String> invoiceNotApproved = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        int noInvoice = 0;
        int severalInvoices = 0;
        int needsReview = 0;
        int remaining = 0;
        String lastChecked = null;
        long deadline = clock.millis() + BUDGET.toMillis();
        for (int i = 0; i < backlog.size(); i++) {
            if (clock.millis() >= deadline) {
                remaining = backlog.size() - i;
                break;
            }
            Delivery delivery = backlog.get(i);
            try {
                switch (linkAndSync(storeId, provider, delivery)) {
                    case SYNCED -> synced.add(delivery.getShortenedDeliveryId());
                    case SYNCED_INVOICE_NOT_APPROVED -> {
                        synced.add(delivery.getShortenedDeliveryId());
                        invoiceNotApproved.add(delivery.getShortenedDeliveryId());
                    }
                    case NO_INVOICE -> noInvoice++;
                    case SEVERAL_INVOICES -> severalInvoices++;
                    case NEEDS_REVIEW -> needsReview++;
                }
            } catch (RuntimeException e) {
                // one delivery the invoicing system cannot answer for must not stop all the others
                log.error("Purchase invoice of delivery {} could not be linked and synced automatically", delivery.getDeliveryId(), e);
                failed.add(delivery.getShortenedDeliveryId());
            }
            lastChecked = placeOf(delivery);
        }
        return new InvoiceAutoSyncResult(true, synced, invoiceNotApproved, noInvoice, severalInvoices, needsReview, failed, remaining,
                remaining > 0 ? lastChecked : null);
    }

    /**
     * Where a delivery stands in the backlog: the received ones first, oldest reception first, since their goods
     * receipts wait for the invoice prices; then those on their way by planned date, most of which have no invoice yet.
     * The letters sort after every digit, so a reception time sent by a page of the previous version starts from the top.
     */
    static String placeOf(Delivery delivery) {
        String place = delivery.hasBeenReceived()
                ? "R#" + delivery.getReceivedAt()
                : "T#" + Objects.toString(delivery.getEstimatedDeliveryAt(), DeliveryListKey.UNDATED);
        return place + "#" + delivery.getDeliveryId();
    }

    private Outcome linkAndSync(String storeId, InvoicingProvider provider, Delivery listed) {
        // the backlog comes from the list index, which carries neither the payments nor the provisional-number flag
        Delivery delivery = deliveriesRepository.findById(storeId, listed.getDeliveryId());
        if (delivery == null || delivery.isAwaitingApproval()) {
            return Outcome.NEEDS_REVIEW;
        }
        // a provisional number is the app's placeholder, not the one the supplier puts on the invoice
        if (StringUtils.isBlank(delivery.getExternalDeliveryId()) || delivery.isExternalDeliveryIdProvisional()) {
            return Outcome.NO_INVOICE;
        }
        List<Invoice> invoices = invoicesAwaitingApproval(provider, delivery);
        if (invoices.isEmpty()) {
            return Outcome.NO_INVOICE;
        }
        if (invoices.size() > 1) {
            return Outcome.SEVERAL_INVOICES;
        }
        return switch (perfectMatchInvoiceSync.linkAndSync(storeId, delivery, invoices.get(0))) {
            case SYNCED -> Outcome.SYNCED;
            case SYNCED_INVOICE_NOT_APPROVED -> Outcome.SYNCED_INVOICE_NOT_APPROVED;
            case NEEDS_REVIEW -> Outcome.NEEDS_REVIEW;
        };
    }

    private static List<Invoice> invoicesAwaitingApproval(InvoicingProvider provider, Delivery delivery) {
        List<Invoice> invoices = provider.fetchInvoicesByOrderId(delivery.getExternalDeliveryId(), InvoiceDirection.Purchase);
        // the pro-forma a delivery was created from matches it line by line and would be synced as its VAT invoice
        return invoices == null ? List.of() : invoices.stream()
                .filter(invoice -> !invoice.approved() && !delivery.holdsProforma(invoice.id()))
                .toList();
    }
}
