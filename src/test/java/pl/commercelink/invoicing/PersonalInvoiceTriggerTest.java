package pl.commercelink.invoicing;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import pl.commercelink.documents.Document;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.orders.BillingDetails;
import pl.commercelink.orders.Order;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.orders.OrderItemsRepository;
import pl.commercelink.orders.OrderStatus;
import pl.commercelink.stores.IntegrationType;
import pl.commercelink.stores.InvoicingConfiguration;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PersonalInvoiceTriggerTest {

    private static final String STORE_ID = "store-1";

    @Mock
    private StoresRepository storesRepository;
    @Mock
    private OrderItemsRepository orderItemsRepository;
    @Mock
    private InvoiceCreationEventPublisher publisher;

    @InjectMocks
    private PersonalInvoiceTrigger trigger;

    private Store store;

    @BeforeEach
    void storeWithAutomaticPersonalInvoices() {
        store = new Store();
        store.setStoreId(STORE_ID);
        store.setConfigurationValue(IntegrationType.INVOICING_PROVIDER, "fakturownia");
        InvoicingConfiguration configuration = new InvoicingConfiguration();
        configuration.setAutomaticPersonalInvoices(true);
        store.setInvoicingConfiguration(configuration);
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
    }

    @Test
    void aReceiptOnAConsumerOrderOrdersThePersonalInvoiceSentToTheCustomer() {
        // given
        Order order = consumerOrderWithReceipt();
        order.setStatus(OrderStatus.Completed);

        // when
        trigger.onReceiptAttached(order);

        // then
        verify(publisher).publish(order, DocumentType.InvoicePersonal, true);
    }

    @Test
    void nothingIsOrderedWhileTheSettingIsOff() {
        // given
        store.getInvoicingConfiguration().setAutomaticPersonalInvoices(false);

        // when
        trigger.onReceiptAttached(consumerOrderWithReceipt());

        // then
        verify(publisher, never()).publish(any(), any(), anyBoolean());
    }

    @Test
    void nothingIsOrderedForAStoreWithoutAnInvoicingSystem() {
        // given
        store.removeIntegration(IntegrationType.INVOICING_PROVIDER);

        // when
        trigger.onReceiptAttached(consumerOrderWithReceipt());

        // then
        verify(publisher, never()).publish(any(), any(), anyBoolean());
    }

    @Test
    void nothingIsOrderedForABusinessOrderOrOneAlreadyInvoiced() {
        // given
        Order business = consumerOrderWithReceipt();
        business.getBillingDetails().setTaxId("5250000000");
        Order invoiced = consumerOrderWithReceipt();
        invoiced.addDocument(new Document("inv-1", "FV/1", null, DocumentType.InvoicePersonal));

        // when
        trigger.onReceiptAttached(business);
        trigger.onReceiptAttached(invoiced);

        // then
        verify(publisher, never()).publish(any(), any(), anyBoolean());
    }

    @Test
    void incompleteBillingDetailsLeaveTheInvoiceToTheOperator() {
        // given
        Order order = consumerOrderWithReceipt();
        order.getBillingDetails().setCity(null);

        // when
        trigger.onReceiptAttached(order);

        // then
        verify(publisher, never()).publish(any(), any(), anyBoolean());
    }

    @Test
    void aReturnedItemLeavesTheOrderWithoutTheInvoiceAsWystawDoes() {
        // given
        Order order = consumerOrderWithReceipt();
        OrderItem returned = new OrderItem();
        returned.markAsReturned();
        when(orderItemsRepository.findByOrderId("order-1")).thenReturn(List.of(returned));

        // when
        trigger.onReceiptAttached(order);

        // then
        verify(publisher, never()).publish(any(), any(), anyBoolean());
    }

    @Test
    void anOrderWithoutAReceiptIsLeftAlone() {
        // given
        Order order = consumerOrderWithReceipt();
        order.getDocuments().clear();

        // when
        trigger.onReceiptAttached(order);

        // then
        verify(publisher, never()).publish(any(), any(), anyBoolean());
    }

    @Test
    void aFailedRequestNeverBreaksTheReceipt() {
        // given
        Order order = consumerOrderWithReceipt();
        doThrow(new IllegalStateException("queue down")).when(publisher).publish(order, DocumentType.InvoicePersonal, true);

        // when / then
        assertThatCode(() -> trigger.onReceiptAttached(order)).doesNotThrowAnyException();
    }

    private static Order consumerOrderWithReceipt() {
        Order order = new Order(STORE_ID);
        order.setOrderId("order-1");
        BillingDetails billing = new BillingDetails();
        billing.setName("Jan");
        billing.setSurname("Kowalski");
        billing.setStreetAndNumber("Prosta 1");
        billing.setPostalCode("00-001");
        billing.setCity("Warszawa");
        billing.setCountry("PL");
        billing.setEmail("jan@example.com");
        order.setBillingDetails(billing);
        order.addDocument(new Document("order-1-R1", "PAR/1", null, DocumentType.Receipt));
        return order;
    }
}
