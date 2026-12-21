package pl.commercelink.invoicing;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.orders.Order;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.stores.IntegrationType;
import pl.commercelink.stores.Store;

import java.util.List;
import java.util.Optional;

/**
 * Why "Wystaw" cannot issue a document from the invoicing system for an order now. The one place the order page, the
 * controller and the queue listener ask, so the menu never offers what the controller refuses, and the listener skips
 * what changed between the click and the issuing.
 */
@Getter
@RequiredArgsConstructor
public enum InvoiceIssueRefusal {

    NOT_ISSUABLE("error.message.no.eligible.invoice.to.create", false),
    /** An e-receipt attempt owns the sale: an invoice would be a second document for it. */
    RECEIPT_OWNS_SALE("receipts.invoicing.blocked", false),
    /** The consumer's invoice is issued to the e-receipt, never instead of one that is on its way. */
    RECEIPT_ON_ITS_WAY("receipts.invoicing.personal.wait", false),
    NO_INVOICING_SYSTEM("order.invoicing.noProvider", true),
    /** A store without an invoicing system issues no consumer invoices at all, so the entry would only be noise. */
    NO_INVOICING_SYSTEM_FOR_PERSONAL("order.invoicing.noProvider", false),
    BILLING_INCOMPLETE("order.invoicing.billingIncomplete", true),
    /**
     * A returned item is priced at 0, so an invoice built from the order would no longer say what was sold (and what
     * its receipt says), and the app issues no correction that would explain the difference.
     */
    PERSONAL_AFTER_RETURN("order.invoicing.personal.afterReturn", true);

    private final String messageKey;
    /** The type stays in the menu, greyed with the reason, because the operator can act on it; otherwise it is left out. */
    private final boolean shownInMenu;

    public static Optional<InvoiceIssueRefusal> of(Order order, DocumentType type, Store store, List<OrderItem> items,
                                                   boolean receiptAttemptOwnsSale) {
        boolean personal = type == DocumentType.InvoicePersonal;
        if (!order.getIssuableDocumentTypes().contains(type)) {
            return Optional.of(NOT_ISSUABLE);
        }
        if (receiptAttemptOwnsSale && !(personal && order.hasReceipt())) {
            return Optional.of(personal ? RECEIPT_ON_ITS_WAY : RECEIPT_OWNS_SALE);
        }
        if (store == null || !store.hasIntegration(IntegrationType.INVOICING_PROVIDER)) {
            return Optional.of(personal ? NO_INVOICING_SYSTEM_FOR_PERSONAL : NO_INVOICING_SYSTEM);
        }
        if (order.getBillingDetails() == null || !order.getBillingDetails().isProperlyFilled()) {
            return Optional.of(BILLING_INCOMPLETE);
        }
        if (personal && items.stream().anyMatch(OrderItem::isReturned)) {
            return Optional.of(PERSONAL_AFTER_RETURN);
        }
        return Optional.empty();
    }
}
