package pl.commercelink.orders.fulfilment;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pl.commercelink.orders.Order;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.orders.OrderItemsRepository;
import pl.commercelink.orders.OrdersRepository;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SupplierAllocationEventListenerTest {

    private static final String STORE_ID = "store-1";
    private static final String ORDER_ID = "order-1";

    @Mock
    private StoresRepository storesRepository;
    @Mock
    private OrdersRepository ordersRepository;
    @Mock
    private OrderItemsRepository orderItemsRepository;
    @Mock
    private AutomatedSupplierFulfilment suppliers;
    @InjectMocks
    private SupplierAllocationEventListener listener;
    @Captor
    private ArgumentCaptor<List<OrderItem>> allocated;

    private final Store store = new Store();

    @Test
    void onlyTheNamedItemsGoToTheSupplierStepReadConsistently() {
        // given
        OrderItem named = item();
        OrderItem other = item();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        when(ordersRepository.findByIdConsistently(STORE_ID, ORDER_ID)).thenReturn(new Order());
        when(orderItemsRepository.findByOrderIdConsistently(ORDER_ID)).thenReturn(List.of(named, other));

        // when
        listener.handleMessage(new SupplierAllocationRequest(STORE_ID, ORDER_ID, List.of(named.getItemId())));

        // then
        verify(suppliers).run(eq(store), any(), allocated.capture());
        assertThat(allocated.getValue()).containsExactly(named);
        verify(orderItemsRepository, never()).findByOrderId(any());
    }

    @Test
    void orderThatIsGoneIsSkipped() {
        // given
        when(storesRepository.findById(STORE_ID)).thenReturn(store);

        // when
        listener.handleMessage(new SupplierAllocationRequest(STORE_ID, ORDER_ID, List.of("item-1")));

        // then
        verifyNoInteractions(suppliers, orderItemsRepository);
    }

    @Test
    void itemsRemovedMeanwhileLeaveNothingToAllocate() {
        // given
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        when(ordersRepository.findByIdConsistently(STORE_ID, ORDER_ID)).thenReturn(new Order());
        when(orderItemsRepository.findByOrderIdConsistently(ORDER_ID)).thenReturn(List.of(item()));

        // when
        listener.handleMessage(new SupplierAllocationRequest(STORE_ID, ORDER_ID, List.of("removed-item")));

        // then
        verifyNoInteractions(suppliers);
    }

    @Test
    void failedStepFailsTheMessageSoItEndsInTheDeadLetterQueue() {
        // given
        OrderItem named = item();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        when(ordersRepository.findByIdConsistently(STORE_ID, ORDER_ID)).thenReturn(new Order());
        when(orderItemsRepository.findByOrderIdConsistently(ORDER_ID)).thenReturn(List.of(named));
        doThrow(new IllegalStateException("inventory unavailable")).when(suppliers).run(any(), any(), any());

        // when / then
        assertThatThrownBy(() -> listener.handleMessage(
                new SupplierAllocationRequest(STORE_ID, ORDER_ID, List.of(named.getItemId()))))
                .isInstanceOf(IllegalStateException.class);
    }

    private static OrderItem item() {
        return new OrderItem(ORDER_ID, "Category", "Product", 1, 200, "5900000000014", false);
    }
}
