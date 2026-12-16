package pl.commercelink.orders.fulfilment;

import io.awspring.cloud.sqs.operations.SqsSendOptions;
import io.awspring.cloud.sqs.operations.SqsTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.stores.ConnectionMode;
import pl.commercelink.stores.FulfilmentConfiguration;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoreSupplierConnection;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class SupplierAllocationEventPublisherTest {

    private static final String STORE_ID = "store-1";
    private static final String ORDER_ID = "order-1";

    @Mock
    private SqsTemplate sqsTemplate;
    @Mock(answer = Answers.RETURNS_SELF)
    private SqsSendOptions<Object> options;
    @Mock
    private AutomatedSupplierFulfilment suppliers;
    @Mock
    private ExternalSupplierBinding binding;

    @Test
    @SuppressWarnings("unchecked")
    void productionSendsTheItemsAwaitingASupplierOfTheOrder() {
        // given
        OrderItem awaiting = item();
        OrderItem assigned = item();
        assigned.setDeliveryId("Acme");
        ArgumentCaptor<Consumer<SqsSendOptions<Object>>> captor = ArgumentCaptor.forClass(Consumer.class);

        // when
        publisher("prod").publish(store(true), binding, List.of(awaiting, assigned));

        // then
        verify(sqsTemplate).send(captor.capture());
        captor.getValue().accept(options);
        verify(options).queue("order-supplier-allocation-queue.fifo");
        verify(options).messageGroupId(STORE_ID);
        verify(options).payload(new SupplierAllocationRequest(STORE_ID, ORDER_ID, List.of(awaiting.getItemId())));
        verify(options).messageDeduplicationId(
                SupplierAllocationEventPublisher.deduplicationId(ORDER_ID, List.of(awaiting.getItemId())));
        verifyNoInteractions(suppliers);
    }

    @Test
    void productionSendsNothingWhenNoSupplierAllocatesAutomatically() {
        // when
        publisher("prod").publish(store(false), binding, List.of(item()));

        // then
        verifyNoInteractions(sqsTemplate, suppliers);
    }

    @Test
    void productionSendsNothingWhenNoItemAwaitsASupplier() {
        // given
        OrderItem assigned = item();
        assigned.setDeliveryId("Acme");

        // when
        publisher("prod").publish(store(true), binding, List.of(assigned));

        // then
        verifyNoInteractions(sqsTemplate);
    }

    @Test
    void outsideProductionTheSupplierStepRunsAtOnce() {
        // given
        Store store = store(true);
        List<OrderItem> items = List.of(item());

        // when
        publisher("localhost").publish(store, binding, items);

        // then
        verify(suppliers).run(store, binding, items);
        verify(sqsTemplate, never()).send(any(Consumer.class));
    }

    @Test
    void failureNeverReachesTheWarehouseStep() {
        // given
        Store store = store(true);
        List<OrderItem> items = List.of(item());
        doThrow(new IllegalStateException("inventory unavailable")).when(suppliers).run(store, binding, items);

        // when / then
        assertThatCode(() -> publisher("localhost").publish(store, binding, items)).doesNotThrowAnyException();
    }

    @Test
    void deduplicationIdTellsApartItemsAddedToTheSameOrder() {
        // when
        String first = SupplierAllocationEventPublisher.deduplicationId(ORDER_ID, List.of("a", "b"));
        String sameItems = SupplierAllocationEventPublisher.deduplicationId(ORDER_ID, List.of("b", "a"));
        String addedLater = SupplierAllocationEventPublisher.deduplicationId(ORDER_ID, List.of("c"));

        // then
        assertThat(sameItems).isEqualTo(first);
        assertThat(addedLater).isNotEqualTo(first);
    }

    private SupplierAllocationEventPublisher publisher(String env) {
        return new SupplierAllocationEventPublisher(env, sqsTemplate, suppliers);
    }

    private static OrderItem item() {
        return new OrderItem(ORDER_ID, "Category", "Product", 1, 200, "5900000000014", false);
    }

    private static Store store(boolean allocating) {
        StoreSupplierConnection connection = new StoreSupplierConnection("Acme", ConnectionMode.OWN, false, false);
        connection.setAutomatedOrderAllocation(allocating);
        FulfilmentConfiguration configuration = new FulfilmentConfiguration();
        configuration.setSupplierConnections(new ArrayList<>(List.of(connection)));
        Store store = new Store();
        store.setStoreId(STORE_ID);
        store.setFulfilmentConfiguration(configuration);
        return store;
    }
}
