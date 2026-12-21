package pl.commercelink.invoicing;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pl.commercelink.documents.Document;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.orders.BillingDetails;
import pl.commercelink.orders.Order;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.orders.OrderItemsRepository;
import pl.commercelink.orders.OrdersRepository;
import pl.commercelink.receipts.ReceiptAttemptService;
import pl.commercelink.stores.IntegrationType;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;

import java.util.List;

import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InvoiceCreationEventListenerTest {

    private static final String STORE_ID = "store-1";
    private static final String ORDER_ID = "order-1";

    @Mock
    private InvoicingService invoicingService;
    @Mock
    private OrdersRepository ordersRepository;
    @Mock
    private OrderItemsRepository orderItemsRepository;
    @Mock
    private StoresRepository storesRepository;
    @Mock
    private ReceiptAttemptService receiptAttemptService;

    @InjectMocks
    private InvoiceCreationEventListener listener;

    @BeforeEach
    void storeWithAnInvoicingSystem() {
        Store store = new Store();
        store.setConfigurationValue(IntegrationType.INVOICING_PROVIDER, "invoicing-dev");
        lenient().when(storesRepository.findById(STORE_ID)).thenReturn(store);
    }

    @Test
    void aPersonalInvoiceIsIssuedInsteadOfAReceipt() {
        // given
        Order order = consumerOrder();
        when(ordersRepository.findByIdConsistently(STORE_ID, ORDER_ID)).thenReturn(order);
        when(invoicingService.createInvoice(order, DocumentType.InvoicePersonal, true))
                .thenReturn(new InvoicingService.OperationResult("inv-1", "FV/1", null, null));

        // when
        listener.handleMessage(request());

        // then
        verify(invoicingService).createInvoice(order, DocumentType.InvoicePersonal, true);
    }

    @Test
    void noPersonalInvoiceInsteadOfAnEReceiptStartedSinceTheClick() {
        // given
        Order order = consumerOrder();
        when(ordersRepository.findByIdConsistently(STORE_ID, ORDER_ID)).thenReturn(order);
        when(receiptAttemptService.blocksManualReceipt(STORE_ID, ORDER_ID)).thenReturn(true);

        // when
        listener.handleMessage(request());

        // then
        verifyNoInteractions(invoicingService);
    }

    @Test
    void aPersonalInvoiceIsIssuedToTheEReceiptOnTheOrder() {
        // given: the attempt still owns the receipt, and its document is on the order
        Order order = consumerOrder();
        order.addDocument(new Document(ORDER_ID + ":R1", "PAR/1", null, DocumentType.Receipt));
        when(ordersRepository.findByIdConsistently(STORE_ID, ORDER_ID)).thenReturn(order);
        when(receiptAttemptService.blocksManualReceipt(STORE_ID, ORDER_ID)).thenReturn(true);
        when(invoicingService.createInvoice(order, DocumentType.InvoicePersonal, true))
                .thenReturn(new InvoicingService.OperationResult("inv-1", "FV/1", null, null));

        // when
        listener.handleMessage(request());

        // then
        verify(invoicingService).createInvoice(order, DocumentType.InvoicePersonal, true);
    }

    @Test
    void aRedeliveredRequestIssuesNoSecondPersonalInvoice() {
        // given
        Order order = consumerOrder();
        order.addDocument(new Document("inv-1", "FV/1", null, DocumentType.InvoicePersonal));
        when(ordersRepository.findByIdConsistently(STORE_ID, ORDER_ID)).thenReturn(order);

        // when
        listener.handleMessage(request());

        // then
        verifyNoInteractions(invoicingService);
    }

    @Test
    void aReturnRecordedSinceTheClickSkipsThePersonalInvoiceWithoutFailing() {
        // given
        Order order = consumerOrder();
        OrderItem returned = new OrderItem();
        returned.markAsReturned();
        when(ordersRepository.findByIdConsistently(STORE_ID, ORDER_ID)).thenReturn(order);
        when(orderItemsRepository.findByOrderId(ORDER_ID)).thenReturn(List.of(returned));

        // when
        listener.handleMessage(request());

        // then
        verifyNoInteractions(invoicingService);
    }

    private static InvoiceCreationRequest request() {
        return new InvoiceCreationRequest(STORE_ID, ORDER_ID, DocumentType.InvoicePersonal, true);
    }

    private static Order consumerOrder() {
        Order order = new Order();
        order.setStoreId(STORE_ID);
        order.setOrderId(ORDER_ID);
        BillingDetails billing = new BillingDetails();
        billing.setName("Anna");
        billing.setEmail("anna@example.pl");
        billing.setStreetAndNumber("Polna 1");
        billing.setPostalCode("00-001");
        billing.setCity("Warszawa");
        billing.setCountry("PL");
        order.setBillingDetails(billing);
        return order;
    }
}
