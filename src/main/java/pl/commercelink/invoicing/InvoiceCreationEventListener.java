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
import pl.commercelink.stores.StoresRepository;

import java.util.Optional;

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
    private StoresRepository storesRepository;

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
        Optional<InvoiceIssueRefusal> refusal = personalInvoiceRefusal(order, documentType);
        if (refusal.isPresent()) {
            log.warn("Personal invoice for order {} of store {} skipped: {}",
                    order.getOrderId(), order.getStoreId(), refusal.get());
            return;
        }
        boolean sendEmail = payload.isSendEmail() && documentType != DocumentType.Order;

        InvoicingService.OperationResult result = invoicingService.createInvoice(order, documentType, sendEmail);

        if (result.hasError()) {
            throw new RuntimeException("Failed to create invoice for order " + order.getOrderId() + ": " + result.getErrorMessage());
        }
    }

    // What the page refuses is skipped here, not failed: a second click and a redelivered message find the invoice
    // already there, and an e-receipt or a return may have come since the click. The other types are checked by the
    // service alone, as before.
    private Optional<InvoiceIssueRefusal> personalInvoiceRefusal(Order order, DocumentType documentType) {
        if (documentType != DocumentType.InvoicePersonal) {
            return Optional.empty();
        }
        return InvoiceIssueRefusal.of(order, documentType, storesRepository.findById(order.getStoreId()),
                orderItemsRepository.findByOrderId(order.getOrderId()),
                receiptAttemptService.blocksManualReceipt(order.getStoreId(), order.getOrderId()));
    }
}
