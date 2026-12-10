package pl.commercelink.orders.fulfilment;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import pl.commercelink.inventory.supplier.SupplierLabelMap;
import pl.commercelink.inventory.supplier.SupplierLabels;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.orders.event.AutomatedSupplierAllocationDetails;
import pl.commercelink.orders.event.AutomatedSupplierAllocationDetails.Line;
import pl.commercelink.orders.event.EventType;
import pl.commercelink.orders.event.OrderEvent;
import pl.commercelink.orders.event.OrderEventsRepository;
import pl.commercelink.stores.Store;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Writes into the order's history which items were allocated to a supplier without an operator: an allocated item
 * looks exactly like one allocated by hand, so this event is the only trace. Runs after the allocation is saved; a
 * failure is logged and never undoes it.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class AutomatedSupplierAllocationRecorder {

    private final OrderEventsRepository orderEvents;
    private final SupplierLabels supplierLabels;

    void record(Store store, List<OrderItem> allocated, List<FulfilmentItem> chosen) {
        try {
            SupplierLabelMap labels = supplierLabels.forStore(store);
            Map<String, List<OrderItem>> byOrderId = allocated.stream()
                    .filter(OrderItem::isInAllocation)
                    .collect(Collectors.groupingBy(OrderItem::getOrderId));
            byOrderId.forEach((orderId, items) -> {
                OrderEvent event = new OrderEvent(orderId, EventType.action, OrderEvent.AUTOMATED_SUPPLIER_ALLOCATION,
                        LocalDateTime.now());
                event.setDetails(AutomatedSupplierAllocationDetails.encode(linesOf(items, chosen, labels)));
                orderEvents.save(event);
            });
        } catch (RuntimeException e) {
            log.error("Could not record the automated supplier allocation of store {}", store.getStoreId(), e);
        }
    }

    private static List<Line> linesOf(List<OrderItem> items, List<FulfilmentItem> chosen, SupplierLabelMap labels) {
        return items.stream()
                .flatMap(item -> chosen.stream().filter(candidate -> candidate.isFor(item)).limit(1)
                        .map(candidate -> new Line(item.getName(), String.valueOf(item.getQty()),
                                labels.of(item.getDeliveryId()), money(candidate.getSource().getPriceGross()),
                                money(AutomatedSupplierFulfilment.profitOf(candidate)))))
                .toList();
    }

    private static String money(double amount) {
        return String.format(Locale.ROOT, "%.2f", amount);
    }
}
