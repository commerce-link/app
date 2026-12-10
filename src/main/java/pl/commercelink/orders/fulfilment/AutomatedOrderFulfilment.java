package pl.commercelink.orders.fulfilment;

import pl.commercelink.inventory.Inventory;
import pl.commercelink.inventory.supplier.SupplierRegistry;
import pl.commercelink.orders.Order;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.orders.OrderItemsRepository;
import pl.commercelink.orders.OrderLifecycle;
import pl.commercelink.orders.OrdersRepository;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;
import pl.commercelink.warehouse.WarehouseFulfilmentService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/** The warehouse step of the automated fulfilment; the bean the callers use is {@link AutomatedSupplierFulfilment}. */
public class AutomatedOrderFulfilment extends OrderFulfilment {

    final Inventory inventory;
    final StoresRepository storesRepository;

    public AutomatedOrderFulfilment(Inventory inventory, OrdersRepository ordersRepository, OrderLifecycle orderLifecycle, OrderItemsRepository orderItemsRepository, WarehouseFulfilmentService warehouseFulfilmentService, StoresRepository storesRepository) {
        super(ordersRepository, orderItemsRepository, orderLifecycle, warehouseFulfilmentService);

        this.inventory = inventory;
        this.storesRepository = storesRepository;
    }

    public void run(String storeId, List<OrderItem> orderItems) {
        reserveInWarehouse(storeId, bindingOf(storeId, storesRepository.findById(storeId), orderItems), orderItems);
    }

    /** Returns the given items as the warehouse left them, the unreserved rest of a partly reserved item included. */
    List<OrderItem> reserveInWarehouse(String storeId, ExternalSupplierBinding binding, List<OrderItem> orderItems) {
        FulfilmentGroupsGenerator generator = FulfilmentGroupsGenerator.builder()
                .withInventory(inventory.withWarehouseDataOnly(storeId))
                .withAcceptedSupplier(SupplierRegistry.WAREHOUSE)
                .withCandidateFilter(binding)
                .build();

        List<FulfilmentItem> fulfilmentItems = generator.run(orderItems);

        List<OrderItem> acceptedOrderItems = orderItems.stream()
                .map(i -> accept(i, fulfilmentItems))
                .filter(Optional::isPresent)
                .map(Optional::get)
                .collect(Collectors.toList());

        Map<String, OrderItem> byItemId = new LinkedHashMap<>();
        orderItems.forEach(item -> byItemId.put(item.getItemId(), item));
        super.commit(storeId, acceptedOrderItems).forEach(item -> byItemId.put(item.getItemId(), item));
        return new ArrayList<>(byItemId.values());
    }

    ExternalSupplierBinding bindingOf(String storeId, Store store, List<OrderItem> orderItems) {
        return ExternalSupplierBinding.of(store, ordersOf(storeId, orderItems));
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
