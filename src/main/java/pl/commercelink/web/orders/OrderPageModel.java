package pl.commercelink.web.orders;

import pl.commercelink.documents.DocumentType;
import pl.commercelink.inventory.supplier.SupplierLabelMap;
import pl.commercelink.orders.OrderReview;
import pl.commercelink.orders.OrderReviewStatus;
import pl.commercelink.orders.Payment;
import pl.commercelink.payments.api.PaymentSource;
import pl.commercelink.products.ProductCatalog;
import pl.commercelink.receipts.ReceiptPageProblem;
import pl.commercelink.web.dtos.RoutedSupplierView;
import pl.commercelink.web.dtos.SplitGroupPreviewDto;

import java.util.Arrays;
import java.util.List;
import pl.commercelink.orders.event.AutomatedSupplierAllocationDetails;
import java.util.Map;

/**
 * Everything the order details page shows, worked out once. closed = Completed or Cancelled; readOnly =
 * closed or a super admin looking at a store's order. The template only prints.
 */
public record OrderPageModel(String orderId, String shortId, String backHref, boolean closed, boolean readOnly,
                             boolean superAdmin, boolean admin, String storeName, Header header,
                             ItemsCard items,
                             ShipmentsCard shipments, DocumentsCard documents, PaymentsCard payments,
                             CustomerView customer, OrderSettingsView settings, FinancesView finances,
                             HistoryCard history, OrderStatusOptions statusOptions) {

    /** The back link names the list the operator came from: the archive or the open orders. */
    public String backLabelKey() {
        return OrderBackLink.isArchive(backHref) ? "orders.archive.title" : "orders.list.title";
    }

    /**
     * cancelledAt: when the order was cancelled, null for an open order and for one cancelled before the date was
     * recorded; cancelLockedKey: why "Cancel order" is greyed although the order could otherwise be cancelled (an
     * e-receipt being issued), null for the general reason; cancelUnavailableKey: that general reason, which names
     * what the order still lacks (see OrderPageModelFactory#cancelUnavailableKey); cancelMessage: the confirmation,
     * with the fiscalised-receipt warning.
     */
    public record Header(String statusKey, String statusTone, boolean canChangeStatus, boolean completedAutomatically,
                         String clientName, String sourceName, String sourceTypeKey, String orderedAt, String cancelledAt,
                         String total,
                         String fulfilmentTypeShortKey, String fulfilmentTypeIcon, String externalOrderId, RoutedSupplierView routedSupplier,
                         String splitFromShortId, String splitFromHref, String clientOrderUrl, PrimaryAction primaryAction,
                         String cardHref, String collectionHref, boolean canCancel,
                         String cancelLockedKey, String cancelUnavailableKey, String cancelMessage, boolean canDelete,
                         String deleteMessage, String rmaHref) {
    }

    public record PrimaryAction(String labelKey, String href, String icon) {
    }

    public record ItemsCard(List<OrderItemRow> products, List<OrderItemRow> services, int count, boolean selectable,
                            boolean canAddItems, String addItemsReasonKey, boolean canAddSerials,
                            List<SerialItemRow> serialItems, List<BulkActionButton> bulkActions, boolean bulkAvailable,
                            List<ProductCatalog> catalogs, List<SupplierLabelMap.Option> suppliers,
                            Map<String, SplitGroupPreviewDto> splitPreviews) {

        /**
         * Whether addItemsReasonKey is a whole sentence shown as it is ("Trwa wystawianie e-paragonu — pozycji nie
         * dodasz."), not a short reason after the "Dodawanie pozycji:" prefix.
         */
        public boolean addItemsReasonIsSentence() {
            return addItemsReasonKey != null && addItemsReasonKey.startsWith("order.items.add.locked.receipt");
        }

        /** The drop-downs of the selection row, each with its actions in the order of BulkAction; none is empty. */
        public List<BulkMenu> bulkMenus() {
            return Arrays.stream(BulkAction.Menu.values())
                    .map(menu -> new BulkMenu(menu, bulkActions.stream().filter(b -> b.action().menu() == menu).toList()))
                    .filter(menu -> !menu.actions().isEmpty())
                    .toList();
        }

        /** The action standing on its own at the end of the selection row (REMOVE), or null when the order offers none. */
        public BulkActionButton bulkStandalone() {
            return bulkActions.stream().filter(b -> b.action().menu() == null).findFirst().orElse(null);
        }
    }

    public record BulkMenu(BulkAction.Menu menu, List<BulkActionButton> actions) {
    }

    /** The serial-number dialog needs no cost, so it gets a slim row instead of the raw OrderItem. */
    public record SerialItemRow(String itemId, String name, String mfn, int qty, String deliveryLabel, String serialNo) {
    }

    /** reasonKey/shortReasonKey: the sentence and the few words saying why the action is unavailable, or null. */
    public record BulkActionButton(BulkAction action, boolean available, String reasonKey, String shortReasonKey, String href) {

        static BulkActionButton of(BulkAction action, BulkReason reason, String href) {
            return new BulkActionButton(action, reason == null, reason == null ? null : reason.key(),
                    reason == null ? null : reason.shortKey(), href);
        }
    }

    /**
     * emptyKey: what the card says with no shipment, i.e. what the viewer can do about it now. forms: one edit form per
     * shipment, in the order of rows; blank: the form of "Add shipment". Both empty/null on a read-only page.
     * cancellationPollHref: the JSON shipments state the page polls while a command of
     * one of its shipments waits for the provider (a cancellation, a creation or a pickup order), reloading once none
     * does; null when nothing waits or the page is read-only. "Zamów odbiór" is not here: it is ordered from the orders
     * list, for every package of the store at once (client decision 2026-10-07).
     */
    public record ShipmentsCard(List<ShipmentRow> rows, String emptyKey, String cancellationPollHref,
                                List<OrderShipmentForm> forms, OrderShipmentForm blank) {
    }

    /**
     * number counts from 1. editHref leads to the shipment page (its dialog, dialogId, intercepts it) and removeHref to
     * the removal confirmation; both null on a read-only page. For a shipment of a delivered order, one with a delivery
     * date and one with a courier order (cancelled with "Cancel shipment" instead) removeHref is null and
     * removeReasonKey says why, so "Remove" shows greyed with that reason instead of disappearing. The only shipment
     * with nothing but the delivery choice has neither: removing it would change nothing. removeMessageKey and
     * removeActionKey are the confirmation's text and button, which say when the removal delivers the order or moves it
     * back to Realization. placeholder: the order's only shipment holds nothing but the customer's delivery choice, so the
     * row reads as "no shipment yet" with "Uzupełnij" instead of a shipment waiting to go out.
     * cancellationKey and cancellationTone: the pill of the courier cancellation, null without one.
     * stateKey with stateArgs and stateTone: the line of a shipment created through an integration (OrderLabels
     * #shipmentState), null for one typed in by hand; stateInProgress: it waits for the provider (spinner). A shipment
     * being created or whose creation failed has no editHref: the form would rebuild it without its command.
     * labelHref: "Pobierz etykietę", when the store's integration hands out labels of the package; retryHref: "Spróbuj
     * ponownie" of a failed creation, the shipping page with the fields filled from the order. integration: the name of
     * the shipment's shipping integration (ShippingIntegrationNames), the argument of the tracking and cancellation
     * pills and of the removal confirmation, which name it. integrationPill: the shipment's integration name when
     * the store ships through several, else null; integrationNoteKey: a sentence about the integration (Wysyłam z
     * Allegro adds the number to the Allegro order itself), null for others; cancelHref: "Cancel shipment" of this
     * row's courier order (the confirmation page, data-cl-confirm intercepts it); cancelReasonKey: it is greyed with
     * this reason (its argument is integration). cancellationReason: the provider's words for refusing the cancellation,
     * the second argument of the failed-with-reason pill, null without one.
     */
    public record ShipmentRow(int number, String typeKey, String carrier, String trackingNo, String trackingUrl,
                              String pickupPoint, String shippedAt, String deliveredAt, String trackingKey,
                              String trackingTone, String trackingHelpKey, String cancellationKey,
                              String cancellationTone, String dialogId, String editHref,
                              String removeHref, String removeReasonKey, String removeMessageKey,
                              String removeActionKey, boolean placeholder, String stateKey, Object[] stateArgs,
                              String stateTone, boolean stateInProgress, String labelHref, String retryHref,
                              String integration, String integrationPill, String integrationNoteKey,
                              String cancelHref, String cancelReasonKey, String cancellationReason) {

        /** The ⋯ menu holds the rare and blocking actions: edit, cancel and remove, live or greyed with a reason. */
        public boolean hasMenu() {
            return editHref != null || removeHref != null || removeReasonKey != null || cancelHref != null
                    || cancelReasonKey != null;
        }

        /** Any action of the row is offered, live or greyed with its reason. */
        public boolean hasActions() {
            return hasMenu() || labelHref != null || retryHref != null;
        }
    }

    /**
     * emptyKey takes the next type's label as its argument: "Issue" makes it, or "Add document" when it is typed by hand.
     * receipt: the order's e-receipt, or null when it has no attempt; its document is not repeated in rows.
     * addLockedKey: why "Add document" shows greyed (an e-receipt being issued), null when it is available or simply
     * absent. canIssueReceipt: "E-paragon" in the "Issue" menu; issueReceiptBlockedKey: it is shown greyed with this
     * reason (a POS sale without the customer's e-mail), null when it can run.
     */
    public record DocumentsCard(List<DocumentRow> rows, ReceiptRow receipt, String emptyKey, boolean canAdd,
                                String addLockedKey, List<OrderLabels.Option<DocumentType>> manualTypes,
                                DocumentType nextType, String nextTypeKey, List<OrderLabels.Option<DocumentType>> issuable,
                                boolean goodsIssue, boolean canIssueReceipt, String issueReceiptBlockedKey,
                                boolean canIssue, String today,
                                List<ReceiptCloseForm> closeForms) {

        /** No document row and no e-receipt: the card shows its empty text. */
        public boolean isEmpty() {
            return rows.isEmpty() && receipt == null;
        }
    }

    /**
     * The order's e-receipt as one row of the documents card: its newest attempt, with the earlier (dead, superseded)
     * attempts under it. number and href once known (href only a web address); dateKey/date say when it was
     * fiscalised or closed by hand; emailKey whether the buyer's e-mail went out or was skipped; problem what went
     * wrong, what the operator should do and the provider's technical hints, null without a problem; problemTone the
     * colour of its cause, that of the pill (ReceiptOrderView.Row#problemTone).
     * The actions are false on a super admin's page; closeHref is the "Zamknij ręcznie" page without JavaScript,
     * closeDialogId its dialog. settled: the attempt fiscalised nothing but the order got its sale document another way
     * (a receipt from the shop's cash register, an invoice) or was cancelled, so the row says nothing is needed, with
     * settledOutcome (why the attempt stopped) when known; settledKey is that sentence's message key, null when not
     * settled. reissueBlockedKey: "Wystaw ponownie" is shown greyed with this reason (a POS sale without the customer's
     * e-mail), null when it can run; reissueConfirmKey is its confirmation text. attachingKey: the receipt is
     * fiscalised but its document is not on the order yet (the locks say so too), null otherwise.
     */
    public record ReceiptRow(String key, int attemptNo, String number, String href, String statusKey, String statusTone,
                             String dateKey, String date, String emailKey, ReceiptPageProblem problem,
                             String problemTone, boolean canCheck,
                             boolean canResendEmail, boolean canClose, boolean canReissue, String reissueBlockedKey,
                             String reissueConfirmKey, String closeDialogId, String closeHref,
                             List<ReceiptEarlierRow> earlier, boolean settled, String settledOutcome, String settledKey,
                             String attachingKey) {

        /** Whether the row offers any action at all (the actions column is left out otherwise). */
        public boolean hasActions() {
            return canCheck || canResendEmail || canClose || canReissue;
        }
    }

    /** An earlier attempt: dead, superseded by a newer one, listed without actions. outcome: why it fiscalised nothing. */
    public record ReceiptEarlierRow(int attemptNo, String statusKey, String statusTone, String outcome) {
    }

    /**
     * prefixKey: the word before the number (OrderLabels#documentPrefix). A row has no action: a document stays on
     * its order, since unpinning one lost its id (owner decision 2026-11-24); an order is corrected past its
     * documents through OrderEditPolicy instead.
     */
    public record DocumentRow(String prefixKey, String number, String href, boolean external, String issuedAt) {
    }

    /**
     * unpaid never goes below zero: an order paid above its total shows overpaidAmount instead. forms: one edit form per
     * payment, in the order of rows, empty on a read-only page. expected, pending and sources feed the shared
     * "Dodaj wpłatę" dialog. editable: payments can be added, edited and removed, which a cancelled order still allows
     * (the refund) although the rest of its page is read-only. pendingChoices is PendingPaymentsJson of the order, the
     * dialog's choice of payment. expectedTotal is what the pending payments wait for together, formatted, null without
     * any; expectedMatches says it is what is unpaid. splits: one "Podziel" dialog per pending payment, empty on a
     * read-only page.
     */
    public record PaymentsCard(List<PaymentRow> rows, String paid, String unpaid, boolean unpaidDue, boolean overpaid,
                               String overpaidAmount, double expected, Payment pending,
                               List<OrderLabels.Option<PaymentSource>> sources, List<OrderPaymentForm> forms,
                               boolean editable, String pendingChoices, String expectedTotal, boolean expectedMatches,
                               List<PaymentSplitView> splits) {
    }

    /**
     * The "Podziel" dialog of a pending payment: action posts PaymentSplitForm with version. source preselects the
     * first part and restSource the last one; expected is what the payment waits for, formatted, and expectedValue the
     * same plain, for the script that counts what is left for the last part.
     */
    public record PaymentSplitView(String dialogId, String action, String version, String sourceKey,
                                   PaymentSource source, PaymentSource restSource, String expected, String expectedValue,
                                   boolean rest) {
    }

    /**
     * pending: a payment recorded with no amount yet (the method is known, the money has not arrived). number counts
     * from 1. editHref leads to the payment page (its dialog, dialogId, intercepts it) and removeHref to the removal
     * confirmation; both null on a read-only page. removeMessageKey is the confirmation's text: removing the only
     * payment says that a pending one with the same method stays. The pending payment has no removeHref and
     * removeReasonKey says why, so "Remove" shows greyed with that reason. expected is what a pending payment waits for,
     * its own amount or, when rest, what is unpaid beyond the other pending payments' amounts; null for money recorded.
     * splitDialogId opens the payment's "Podziel" dialog; null for money recorded and on a read-only page.
     */
    public record PaymentRow(int number, String amount, boolean refund, boolean pending, String sourceKey, String name,
                             String referenceNo, String bankTransactionNo, String bankTransactionDate, String fee,
                             String dialogId, String editHref, String removeHref, String removeMessageKey,
                             String removeReasonKey, String expected, boolean rest, String splitDialogId) {
    }

    public record HistoryCard(List<EventRow> events, OrderReview review, String reviewStatusKey, String reviewRequestedAt,
                              boolean reviewEditable, List<OrderLabels.Option<OrderReviewStatus>> reviewStatuses) {

        public static final int VISIBLE = 3;

        /** How many of the newest events show before the "show earlier events" node; the rest stay in the same list, hidden by script. */
        public int visible() {
            return VISIBLE;
        }

        public List<EventRow> rest() {
            return events.size() <= VISIBLE ? List.of() : events.subList(VISIBLE, events.size());
        }

        /** The label of the "show earlier events" node, in the plural form that fits the number of hidden events. */
        public String moreKey() {
            return "order.history.more." + PluralForm.of(rest().size());
        }
    }

    /**
     * titleKey, with argKey (a message key) or arg (plain text) as its only argument when present; allocations: the
     * items of an automated supplier allocation, listed after the title.
     */
    public record EventRow(String at, String titleKey, String argKey, String arg, List<AllocationRow> allocations) {
    }

    /** price and profit: gross per unit, formatted like every other amount of the order page. */
    public record AllocationRow(String item, int qty, String supplier, String price, String profit) {

        static AllocationRow of(AutomatedSupplierAllocationDetails.Line line) {
            return new AllocationRow(line.item(), line.qty(), line.supplier(),
                    Money.format(line.price().doubleValue()), Money.format(line.profit().doubleValue()));
        }
    }
}
