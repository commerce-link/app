package pl.commercelink.invoicing;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.orders.Order;
import pl.commercelink.orders.OrderItemsRepository;
import pl.commercelink.stores.InvoicingConfiguration;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;

import java.util.Optional;

/**
 * Called once a receipt landed on an order (an e-receipt's document, or one typed in by hand): a store that chose
 * automatic personal invoices gets the consumer's invoice issued to that receipt and sent to the customer. Only
 * receipts attached from now on are covered; turning the setting on issues nothing for earlier orders. Whether the
 * order can get the invoice is {@link InvoiceIssueRefusal}'s to say, as for "Wystaw"; only the receipt and the store's
 * setting are asked here. Never throws: the receipt is on the order whatever happens to the invoice, which "Wystaw"
 * can still issue.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PersonalInvoiceTrigger {

    private final StoresRepository storesRepository;
    private final OrderItemsRepository orderItemsRepository;
    private final InvoiceCreationEventPublisher invoiceCreationEventPublisher;

    public void onReceiptAttached(Order order) {
        try {
            if (!order.hasReceipt()) {
                return;
            }
            Store store = storesRepository.findById(order.getStoreId());
            if (!chosenBy(store)) {
                return;
            }
            // no e-receipt attempt can stand in the way: the rule lets an order that has its receipt through whatever
            // the attempts say, and asking them here would make this class and ReceiptAttemptService need each other
            Optional<InvoiceIssueRefusal> refusal = InvoiceIssueRefusal.of(order, DocumentType.InvoicePersonal, store,
                    orderItemsRepository.findByOrderId(order.getOrderId()), false);
            if (refusal.isPresent()) {
                if (refusal.get() != InvoiceIssueRefusal.NOT_ISSUABLE) {
                    log.warn("No automatic personal invoice for order {} of store {}: {}",
                            order.getOrderId(), order.getStoreId(), refusal.get());
                }
                return;
            }
            invoiceCreationEventPublisher.publish(order, DocumentType.InvoicePersonal, true);
        } catch (RuntimeException e) {
            log.error("Automatic personal invoice for order {} of store {} could not be ordered",
                    order.getOrderId(), order.getStoreId(), e);
        }
    }

    private static boolean chosenBy(Store store) {
        InvoicingConfiguration configuration = store == null ? null : store.getInvoicingConfiguration();
        return configuration != null && configuration.isAutomaticPersonalInvoices();
    }
}
