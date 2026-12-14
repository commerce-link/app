package pl.commercelink.orders.fulfilment;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import pl.commercelink.inventory.Inventory;
import pl.commercelink.inventory.supplier.SupplierRegistry;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.orders.OrderItemsRepository;
import pl.commercelink.orders.OrderLifecycle;
import pl.commercelink.orders.OrdersRepository;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;
import pl.commercelink.stores.SupplierScope;
import pl.commercelink.warehouse.WarehouseFulfilmentService;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * The automated fulfilment of a new order with the supplier step: what the warehouse left is offered to the store's
 * suppliers with "automated order allocation" on, by the algorithm the fulfilment queue suggests suppliers with
 * ({@link FulfilmentSuggestion#exact}), accepted here without an operator. It differs from the queue in two inputs
 * only, both overridable: the offers it reads ({@link #supplierOffers}) and the offers that count
 * ({@link #countedOffers}, the item's minimal profit); items the catalog gives no minimal profit
 * ({@link #itemsToAllocate}) are not offered to suppliers at all. Like the queue for a
 * single order, it does not compare the supplier's quantity with the item's and never divides an item between
 * suppliers.
 */
@Slf4j
@Component
public class AutomatedSupplierFulfilment extends AutomatedOrderFulfilment {

    private final SupplierRegistry supplierRegistry;
    private final AllocationCatalogRules catalogRules;
    private final AutomatedSupplierAllocationRecorder recorder;

    public AutomatedSupplierFulfilment(Inventory inventory, OrdersRepository ordersRepository, OrderLifecycle orderLifecycle, OrderItemsRepository orderItemsRepository, WarehouseFulfilmentService warehouseFulfilmentService, StoresRepository storesRepository, SupplierRegistry supplierRegistry, AllocationCatalogRules catalogRules, AutomatedSupplierAllocationRecorder recorder) {
        super(inventory, ordersRepository, orderLifecycle, orderItemsRepository, warehouseFulfilmentService, storesRepository);

        this.supplierRegistry = supplierRegistry;
        this.catalogRules = catalogRules;
        this.recorder = recorder;
    }

    @Override
    public void run(String storeId, List<OrderItem> orderItems) {
        Store store = storesRepository.findById(storeId);
        ExternalSupplierBinding binding = bindingOf(storeId, store, orderItems);

        // the warehouse always goes first: suppliers get only what it left
        List<OrderItem> leftByWarehouse = reserveInWarehouse(storeId, binding, orderItems);
        try {
            allocateToSuppliers(store, binding, leftByWarehouse);
        } catch (RuntimeException e) {
            // the warehouse part is saved and the items stay New for the operator, as without the supplier step
            log.error("Automated supplier allocation failed for store {}", storeId, e);
        }
    }

    private void allocateToSuppliers(Store store, ExternalSupplierBinding binding, List<OrderItem> orderItems) {
        if (store == null || !store.allocatesOrdersToSuppliersAutomatically()) {
            return;
        }
        // the catalog is read only for an order the warehouse did not cover
        List<OrderItem> leftForSuppliers = orderItems.stream().filter(AutomatedSupplierFulfilment::awaitsSupplier).toList();
        if (leftForSuppliers.isEmpty()) {
            return;
        }
        AllocationCatalogRules.ForStore rules = catalogRules.forStore(store);
        if (!rules.hasAllocatingCategories()) {
            log.warn("Nothing allocated to suppliers automatically in store {}: a supplier has it on, but no manual "
                    + "catalog category does", store.getStoreId());
            return;
        }
        List<OrderItem> awaitingSupplier = itemsToAllocate(rules, leftForSuppliers);
        leftForSuppliers.stream().filter(item -> !awaitingSupplier.contains(item)).forEach(item ->
                log.warn("Order item {} of order {} (SKU {}) not allocated automatically: the catalog gives it no "
                        + "minimal profit", item.getItemId(), item.getOrderId(), item.getSku()));
        if (awaitingSupplier.isEmpty()) {
            return;
        }

        Map<String, Double> bestProfitBelowMin = new HashMap<>();
        Predicate<FulfilmentItem> counted = countedOffers(rules, awaitingSupplier);
        Predicate<FulfilmentItem> countedOrNoted = candidate -> {
            boolean counts = counted.test(candidate);
            if (!counts && candidate.getSource().getPriceGross() > 0) {
                bestProfitBelowMin.merge(candidate.getAllocation().getOrderItemId(), profitOf(candidate), Math::max);
            }
            return counts;
        };
        List<FulfilmentGroup> entries = supplierOffers(store)
                .withCandidateFilter(binding.and(countedOrNoted))
                .build()
                .runWithGrouping(awaitingSupplier);
        suggest(entries);

        List<FulfilmentItem> chosen = entries.stream()
                .filter(FulfilmentGroup::isAccepted)
                .flatMap(group -> group.getFulfilmentItems().stream())
                .toList();
        List<OrderItem> accepted = acceptedOf(awaitingSupplier, chosen);
        awaitingSupplier.stream().filter(item -> !accepted.contains(item))
                .forEach(item -> logNoOffer(item, bestProfitBelowMin.get(item.getItemId())));
        if (accepted.isEmpty()) {
            return;
        }
        recorder.record(store, commit(store.getStoreId(), accepted), chosen);
    }

    private static void logNoOffer(OrderItem item, Double bestProfitBelowMin) {
        if (bestProfitBelowMin == null) {
            log.warn("Order item {} of order {} (SKU {}) not allocated automatically: no offer of a supplier with "
                    + "automated allocation on", item.getItemId(), item.getOrderId(), item.getSku());
            return;
        }
        log.warn("Order item {} of order {} (SKU {}) not allocated automatically: the best offer leaves {} PLN gross "
                        + "per unit, below its minimal profit", item.getItemId(), item.getOrderId(), item.getSku(),
                Math.round(bestProfitBelowMin * 100) / 100.0);
    }

    /** Which of the items waiting for a supplier are offered to suppliers: those the catalog gives a minimal profit. */
    List<OrderItem> itemsToAllocate(AllocationCatalogRules.ForStore rules, List<OrderItem> awaitingSupplier) {
        return awaitingSupplier.stream()
                .filter(item -> rules.minProfitOf(item).isPresent())
                .toList();
    }

    private List<OrderItem> acceptedOf(List<OrderItem> items, List<FulfilmentItem> chosen) {
        return items.stream()
                .map(item -> accept(item, chosen))
                .flatMap(Optional::stream)
                .collect(Collectors.toList());
    }

    /** Whose offers are read: the connections the store lets the automat order from. */
    FulfilmentGroupsGenerator.Builder supplierOffers(Store store) {
        return FulfilmentGroupsGenerator.builder()
                .withInventory(inventory.withEnabledSuppliersOnly(store.getStoreId(), SupplierScope.AUTOMATED_ALLOCATION));
    }

    /** Which of them count: a priced offer that leaves the item's minimal profit; an item without one gets none. */
    Predicate<FulfilmentItem> countedOffers(AllocationCatalogRules.ForStore rules, List<OrderItem> items) {
        Map<String, OrderItem> itemsById = items.stream()
                .collect(Collectors.toMap(OrderItem::getItemId, Function.identity(), (first, second) -> first));
        return candidate -> {
            OrderItem item = itemsById.get(candidate.getAllocation().getOrderItemId());
            if (item == null || candidate.getSource().getPriceGross() <= 0) {
                return false;
            }
            OptionalInt minProfit = rules.minProfitOf(item);
            return minProfit.isPresent() && profitOf(candidate) >= minProfit.getAsInt();
        };
    }

    /** Marks the groups to order as accepted; the queue's suggestion, its cheapest variant. */
    void suggest(List<FulfilmentGroup> entries) {
        new FulfilmentSuggestion(supplierRegistry).exact(entries);
    }

    // an item a supplier was already assigned to (by the operator, or an earlier run) is not the automat's to change
    private static boolean awaitsSupplier(OrderItem item) {
        return item.isNew() && item.isProduct() && item.hasSKU() && item.getDeliveryId() == null && item.getPrice() > 0;
    }

    static double profitOf(FulfilmentItem candidate) {
        return candidate.getAllocation().getOrderItemPrice() - candidate.getSource().getPriceGross();
    }
}
