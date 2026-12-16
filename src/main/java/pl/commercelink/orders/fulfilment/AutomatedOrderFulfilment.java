package pl.commercelink.orders.fulfilment;

import org.springframework.stereotype.Component;
import pl.commercelink.inventory.Inventory;
import pl.commercelink.inventory.supplier.SupplierRegistry;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.orders.OrderItemsRepository;
import pl.commercelink.orders.OrderLifecycle;
import pl.commercelink.orders.OrdersRepository;
import pl.commercelink.warehouse.WarehouseFulfilmentService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** The warehouse step of the automated fulfilment, run by {@link AutomatedFulfilment}. */
@Component
public class AutomatedOrderFulfilment extends OrderFulfilment {

    private final Inventory inventory;

    public AutomatedOrderFulfilment(Inventory inventory, OrdersRepository ordersRepository, OrderLifecycle orderLifecycle, OrderItemsRepository orderItemsRepository, WarehouseFulfilmentService warehouseFulfilmentService) {
        super(ordersRepository, orderItemsRepository, orderLifecycle, warehouseFulfilmentService);

        this.inventory = inventory;
    }

    /** Returns the given items as the warehouse left them, the unreserved rest of a partly reserved item included. */
    List<OrderItem> run(String storeId, ExternalSupplierBinding binding, List<OrderItem> orderItems) {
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

}
