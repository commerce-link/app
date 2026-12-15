package pl.commercelink.orders.fulfilment;

import io.awspring.cloud.sqs.annotation.SqsListener;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import pl.commercelink.orders.Order;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.orders.OrderItemsRepository;
import pl.commercelink.orders.OrdersRepository;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;

import java.util.List;

/**
 * Runs the supplier step for the items a {@link SupplierAllocationRequest} names. The warehouse step saved them in
 * another process just before the message was sent, so the order and its items are read consistently: an older copy
 * of an item the warehouse has reserved would be allocated to a supplier over that reservation.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "application.env", havingValue = "prod", matchIfMissing = false)
public class SupplierAllocationEventListener {

    private final StoresRepository storesRepository;
    private final OrdersRepository ordersRepository;
    private final OrderItemsRepository orderItemsRepository;
    private final AutomatedSupplierFulfilment suppliers;

    @SqsListener(
            value = SupplierAllocationEventPublisher.QUEUE_NAME,
            maxConcurrentMessages = "1",
            maxMessagesPerPoll = "1",
            pollTimeoutSeconds = "20"
    )
    public void handleMessage(SupplierAllocationRequest request) {
        try {
            allocate(request);
        } catch (RuntimeException e) {
            log.error("Automated supplier allocation failed for order {} of store {}",
                    request.getOrderId(), request.getStoreId(), e);
            throw e;
        }
    }

    private void allocate(SupplierAllocationRequest request) {
        Store store = storesRepository.findById(request.getStoreId());
        Order order = ordersRepository.findByIdConsistently(request.getStoreId(), request.getOrderId());
        if (store == null || order == null || request.getItemIds() == null) {
            log.warn("Automated supplier allocation skipped: order {} of store {} not found",
                    request.getOrderId(), request.getStoreId());
            return;
        }
        List<OrderItem> items = orderItemsRepository.findByOrderIdConsistently(request.getOrderId()).stream()
                .filter(item -> request.getItemIds().contains(item.getItemId()))
                .toList();
        if (items.isEmpty()) {
            return;
        }
        suppliers.run(store, ExternalSupplierBinding.of(store, List.of(order)), items);
    }
}
