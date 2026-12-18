package pl.commercelink.invoicing;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.orders.Order;
import pl.commercelink.stores.IntegrationType;
import pl.commercelink.stores.InvoicingConfiguration;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;

/**
 * Called once a receipt landed on an order (an e-receipt's document, or one typed in by hand): a store that chose
 * automatic personal invoices gets the consumer's invoice issued to that receipt and sent to the customer. Only
 * receipts attached from now on are covered; turning the setting on issues nothing for earlier orders. Never throws:
 * the receipt is on the order whatever happens to the invoice, which "Wystaw" can still issue.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PersonalInvoiceTrigger {

    private final StoresRepository storesRepository;
    private final InvoiceCreationEventPublisher invoiceCreationEventPublisher;

    public void onReceiptAttached(Order order) {
        try {
            if (!order.hasReceipt() || !order.canIssuePersonalInvoice() || !enabledFor(order.getStoreId())) {
                return;
            }
            if (order.getBillingDetails() == null || !order.getBillingDetails().isProperlyFilled()) {
                log.warn("No automatic personal invoice for order {} of store {}: its billing details are incomplete",
                        order.getOrderId(), order.getStoreId());
                return;
            }
            invoiceCreationEventPublisher.publish(order, DocumentType.InvoicePersonal, true);
        } catch (RuntimeException e) {
            log.error("Automatic personal invoice for order {} of store {} could not be ordered",
                    order.getOrderId(), order.getStoreId(), e);
        }
    }

    private boolean enabledFor(String storeId) {
        Store store = storesRepository.findById(storeId);
        if (store == null || !store.hasIntegration(IntegrationType.INVOICING_PROVIDER)) {
            return false;
        }
        InvoicingConfiguration configuration = store.getInvoicingConfiguration();
        return configuration != null && configuration.isAutomaticPersonalInvoices();
    }
}
