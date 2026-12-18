package pl.commercelink.invoicing;

import io.awspring.cloud.sqs.annotation.SqsListener;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.orders.Order;
import pl.commercelink.orders.OrderItemsRepository;
import pl.commercelink.orders.OrdersRepository;
import pl.commercelink.receipts.ReceiptAttemptService;

@Slf4j
@Component
public class InvoiceCreationEventListener {

    @Autowired
    private InvoicingService invoicingService;

    @Autowired
    private OrdersRepository ordersRepository;

    @Autowired
    private OrderItemsRepository orderItemsRepository;

    @Autowired
    private ReceiptAttemptService receiptAttemptService;

    @SqsListener(
            value = "order-invoicing-queue.fifo",
            maxConcurrentMessages = "1",
            maxMessagesPerPoll = "1",
            pollTimeoutSeconds = "20"
    )
    public void handleMessage(InvoiceCreationRequest payload) {
        // consistent: the request for a personal invoice is sent right after the receipt was saved on the order
        Order order = ordersRepository.findByIdConsistently(payload.getStoreId(), payload.getOrderId());
        if (order == null) {
            return;
        }

        DocumentType documentType = payload.getDocumentType();
        if (documentType == DocumentType.InvoicePersonal && !mayIssuePersonalInvoice(order)) {
            log.warn("Personal invoice for order {} of store {} skipped: already issued, an e-receipt is on its way, or an item was returned",
                    order.getOrderId(), order.getStoreId());
            return;
        }
        boolean sendEmail = payload.isSendEmail() && documentType != DocumentType.Order;

        InvoicingService.OperationResult result = invoicingService.createInvoice(order, documentType, sendEmail);

        if (result.hasError()) {
            throw new RuntimeException("Failed to create invoice for order " + order.getOrderId() + ": " + result.getErrorMessage());
        }
    }

    // a second click and a redelivered message find the invoice already there; without a receipt the invoice is the
    // sale document itself, so an e-receipt started since the click must not get a second one next to it; a return
    // recorded since the click is the refusal the page gives, not a failure to alert on
    private boolean mayIssuePersonalInvoice(Order order) {
        if (!order.canIssuePersonalInvoice()) {
            return false;
        }
        if (!order.hasReceipt() && receiptAttemptService.blocksManualReceipt(order.getStoreId(), order.getOrderId())) {
            return false;
        }
        return !InvoicingService.hasReturnedItems(orderItemsRepository.findByOrderId(order.getOrderId()));
    }
}
