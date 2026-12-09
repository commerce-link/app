package pl.commercelink.inventory.deliveries;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.invoicing.api.Invoice;
import pl.commercelink.web.dtos.InvoiceSyncPreview;

import java.util.List;
import java.util.Optional;

/**
 * Syncs a delivery with its purchase invoice without showing the operator the preview, which is allowed only for a
 * perfect match ({@link InvoiceSyncPreview#isPerfectMatch()}). Shared by the run over the whole backlog
 * ({@link InvoiceAutoSyncService}) and by the operator's "Powiąż fakturę".
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PerfectMatchInvoiceSync {

    public enum Outcome { SYNCED, SYNCED_INVOICE_NOT_APPROVED, NEEDS_REVIEW }

    private final DeliveriesRepository deliveriesRepository;
    private final InvoiceSyncPreviewBuilder previewBuilder;
    private final InvoiceLinkingService invoiceLinkingService;
    private final InvoiceSyncService invoiceSyncService;

    /** Links the invoice and saves the sync, or changes nothing at all when the operator has something to look at. */
    public Outcome linkAndSync(String storeId, Delivery delivery, Invoice invoice) {
        if (!paymentsAllowSync(invoice, delivery)) {
            return Outcome.NEEDS_REVIEW;
        }
        InvoiceSyncPreview preview = previewBuilder.build(storeId, delivery.getDeliveryId(), invoice.id());
        if (preview == null || !preview.isPerfectMatch()) {
            return Outcome.NEEDS_REVIEW;
        }
        invoiceLinkingService.linkInvoice(storeId, delivery.getDeliveryId(), invoice);
        boolean invoiceApproved = invoiceSyncService.apply(storeId, preview);
        return invoiceApproved ? Outcome.SYNCED : Outcome.SYNCED_INVOICE_NOT_APPROVED;
    }

    /**
     * The step after the operator linked invoices by hand: the one invoice of a received, not yet synced delivery is
     * synced when it is a perfect match. Unlike the backlog run it also takes an invoice already approved in the
     * invoicing system, since the operator chose it.
     *
     * @param linked the invoices the operator's link found
     * @return empty when there is nothing to sync: no invoice found, the delivery not received yet or synced already
     */
    public Optional<Outcome> syncAfterManualLink(String storeId, String deliveryId, List<Invoice> linked) {
        if (linked.isEmpty()) {
            return Optional.empty();
        }
        Delivery delivery = deliveriesRepository.findById(storeId, deliveryId);
        if (delivery == null || !delivery.hasBeenReceived() || !delivery.isMissingInvoiceSync()) {
            return Optional.empty();
        }
        // a provisional number is the app's placeholder, not the one the supplier puts on the invoice
        if (linked.size() > 1 || invoicesOf(delivery) != 1
                || StringUtils.isBlank(delivery.getExternalDeliveryId()) || delivery.isExternalDeliveryIdProvisional()) {
            return Optional.of(Outcome.NEEDS_REVIEW);
        }
        try {
            return Optional.of(linkAndSync(storeId, delivery, linked.get(0)));
        } catch (RuntimeException e) {
            // the link is saved already and stands; the operator syncs from the invoice row
            log.error("Purchase invoice {} linked to delivery {} could not be synced automatically", linked.get(0).id(), deliveryId, e);
            return Optional.of(Outcome.NEEDS_REVIEW);
        }
    }

    private static long invoicesOf(Delivery delivery) {
        return delivery.getDocuments().stream().filter(document -> document.getType() == DocumentType.InvoiceVat).count();
    }

    /**
     * The invoicing system decides for a delivery without a payment: a paid invoice gets it one with the sync
     * (owner's rule, 2026-11-30). A payment the delivery already holds is never changed without the preview, so it
     * has to agree with the invoice (paid in full on both sides); a part payment on either side is the operator's
     * to settle.
     */
    private static boolean paymentsAllowSync(Invoice invoice, Delivery delivery) {
        if (delivery.getPayments().isEmpty()) {
            return invoice.paid() || invoice.unpaid();
        }
        return invoice.paid() && delivery.isFullyPaid();
    }
}
