package pl.commercelink.orders.fulfilment;

import io.awspring.cloud.sqs.operations.SqsTemplate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.stores.Store;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Hands what the warehouse step left over to the supplier step: in production one message per order on its own
 * queue, so the supplier step runs apart from the warehouse step; elsewhere the step is run at once.
 */
@Slf4j
@Component
public class SupplierAllocationEventPublisher {

    static final String QUEUE_NAME = "order-supplier-allocation-queue.fifo";

    private final String env;
    private final SqsTemplate sqsTemplate;
    private final AutomatedSupplierFulfilment suppliers;

    public SupplierAllocationEventPublisher(@Value("${application.env}") String env, SqsTemplate sqsTemplate,
                                            AutomatedSupplierFulfilment suppliers) {
        this.env = env;
        this.sqsTemplate = sqsTemplate;
        this.suppliers = suppliers;
    }

    /** Never throws: the warehouse part is saved, and the items stay New for the operator as without the supplier step. */
    void publish(Store store, ExternalSupplierBinding binding, List<OrderItem> leftByWarehouse) {
        try {
            if (!"prod".equals(env)) {
                suppliers.run(store, binding, leftByWarehouse);
                return;
            }
            if (store == null || !store.allocatesOrdersToSuppliersAutomatically()) {
                return;
            }
            itemIdsByOrderId(leftByWarehouse).forEach((orderId, itemIds) -> send(store.getStoreId(), orderId, itemIds));
        } catch (RuntimeException e) {
            log.error("Automated supplier allocation not started for store {}",
                    store == null ? null : store.getStoreId(), e);
        }
    }

    private static Map<String, List<String>> itemIdsByOrderId(List<OrderItem> leftByWarehouse) {
        return leftByWarehouse.stream()
                .filter(AutomatedSupplierFulfilment::awaitsSupplier)
                .collect(Collectors.groupingBy(OrderItem::getOrderId, LinkedHashMap::new,
                        Collectors.mapping(OrderItem::getItemId, Collectors.toList())));
    }

    private void send(String storeId, String orderId, List<String> itemIds) {
        sqsTemplate.send(to -> to
                .queue(QUEUE_NAME)
                .payload(new SupplierAllocationRequest(storeId, orderId, itemIds))
                .messageGroupId(storeId)
                .messageDeduplicationId(deduplicationId(orderId, itemIds)));
    }

    // by the items, not the order alone: items added to an order within the deduplication window are a new request
    static String deduplicationId(String orderId, List<String> itemIds) {
        String key = orderId + "#" + itemIds.stream().sorted().collect(Collectors.joining(","));
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
