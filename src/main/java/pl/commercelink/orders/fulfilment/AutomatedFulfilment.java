package pl.commercelink.orders.fulfilment;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import pl.commercelink.orders.Order;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.orders.OrdersRepository;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;

import java.util.List;
import java.util.Objects;

/**
 * The automated fulfilment of a new order, and of items added to one: the warehouse step, then the supplier step for
 * what the warehouse left, handed over by {@link SupplierAllocationEventPublisher}.
 */
@Component
@RequiredArgsConstructor
public class AutomatedFulfilment {

    private final StoresRepository storesRepository;
    private final OrdersRepository ordersRepository;
    private final AutomatedOrderFulfilment warehouse;
    private final SupplierAllocationEventPublisher supplierStep;

    public void run(String storeId, List<OrderItem> orderItems) {
        Store store = storesRepository.findById(storeId);
        ExternalSupplierBinding binding = ExternalSupplierBinding.of(store, ordersOf(storeId, orderItems));

        // the warehouse always goes first: suppliers get only what it left
        // sent only after the warehouse step has saved: the supplier step reads the items it left
        supplierStep.publish(store, binding, warehouse.run(storeId, binding, orderItems));
    }

    private List<Order> ordersOf(String storeId, List<OrderItem> orderItems) {
        return orderItems.stream()
                .map(OrderItem::getOrderId)
                .distinct()
                .map(orderId -> ordersRepository.findById(storeId, orderId))
                .filter(Objects::nonNull)
                .toList();
    }
}
