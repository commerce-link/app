package pl.commercelink.inventory.deliveries;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pl.commercelink.documents.Document;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.invoicing.InvoicingProviderFactory;
import pl.commercelink.invoicing.api.Invoice;
import pl.commercelink.invoicing.api.InvoiceDirection;
import pl.commercelink.stores.IntegrationType;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;

import java.util.Collections;
import java.util.List;
import java.util.Optional;

@Component
public class InvoiceLinkingService {

    @Autowired
    private StoresRepository storesRepository;

    @Autowired
    private InvoicingProviderFactory invoicingProviderFactory;

    @Autowired
    private DeliveriesRepository deliveriesRepository;

    /** Links every purchase invoice with the delivery's order number and returns the invoices found. */
    public List<Invoice> linkInvoices(String storeId, String deliveryId) {
        var delivery = deliveriesRepository.findById(storeId, deliveryId);

        // the pro-forma the delivery was created from carries the same order number and is not its purchase invoice
        List<Invoice> found = fetchConnectedDocuments(delivery).stream()
                .filter(inv -> !delivery.holdsProforma(inv.id()))
                .toList();
        for (Invoice inv : found) {
            Document doc = delivery.findDocumentById(inv.id());
            if (doc != null) {
                doc.setNumber(inv.number());
            } else {
                doc = new Document(inv.id(), inv.number(), inv.viewUrl(), DocumentType.InvoiceVat);
                delivery.addDocument(doc);
            }
        }

        deliveriesRepository.save(delivery);
        return found;
    }

    public Optional<Invoice> linkInvoiceById(String storeId, String deliveryId, String invoiceId) {
        if (StringUtils.isEmpty(invoiceId)) {
            return Optional.empty();
        }

        Store store = storesRepository.findById(storeId);
        Invoice inv = invoicingProviderFactory.get(store).fetchInvoiceById(invoiceId.trim(), InvoiceDirection.Purchase);
        if (inv == null) {
            return Optional.empty();
        }

        var delivery = deliveriesRepository.findById(storeId, deliveryId);
        if (delivery.holdsProforma(inv.id())) {
            return Optional.empty();
        }

        Document doc = new Document(inv.id(), inv.number(), inv.viewUrl(), DocumentType.InvoiceVat);
        delivery.addDocument(doc);
        deliveriesRepository.save(delivery);
        return Optional.of(inv);
    }

    public void linkInvoice(String storeId, String deliveryId, Invoice inv) {
        var delivery = deliveriesRepository.findById(storeId, deliveryId);
        if (delivery.findDocumentById(inv.id()) != null) {
            return;
        }
        delivery.addDocument(new Document(inv.id(), inv.number(), inv.viewUrl(), DocumentType.InvoiceVat));
        deliveriesRepository.save(delivery);
    }

    public void unlinkInvoice(String storeId, String deliveryId, String invoiceId) {
        var delivery = deliveriesRepository.findById(storeId, deliveryId);
        Document doc = delivery.findDocumentById(invoiceId);
        delivery.removeDocument(doc);
        deliveriesRepository.save(delivery);
    }

    public List<Invoice> fetchConnectedDocuments(Delivery delivery) {
        Store store = storesRepository.findById(delivery.getStoreId());

        if (!store.hasIntegration(IntegrationType.INVOICING_PROVIDER)) {
            return Collections.emptyList();
        }

        return invoicingProviderFactory.get(store)
                .fetchInvoicesByOrderId(delivery.getExternalDeliveryId(), InvoiceDirection.Purchase);
    }

}
