package pl.commercelink.inventory.deliveries;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import pl.commercelink.orders.event.Event;
import pl.commercelink.orders.event.EventType;
import pl.commercelink.starter.util.OperationResult;

import java.time.LocalDateTime;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class DeliveryUnitCostUpdateService {

    private final DeliveriesQueryService deliveriesQueryService;
    private final DeliveriesRepository deliveriesRepository;
    private final DeliveryCostSync deliveryCostSync;

    public OperationResult<Void> run(String storeId, String deliveryId, String ean, double unitCost) {
        Delivery delivery = deliveriesQueryService.fetchDeliveryWithAllocations(storeId, deliveryId);
        if (delivery.hasBeenReceived() || !delivery.getDocuments().isEmpty()) {
            return OperationResult.failure("error.message.delivery.price.not.editable");
        }

        DeliveryItem item = delivery.getItems().stream()
                .filter(i -> StringUtils.equals(i.getEan(), ean))
                .findFirst()
                .orElse(null);
        if (item == null) {
            return OperationResult.failure("error.message.delivery.qty.item.not.found");
        }
        if (item.getReceivedQty() > 0) {
            return OperationResult.failure("error.message.delivery.price.received");
        }
        if (unitCost < 0) {
            return OperationResult.failure("error.message.delivery.price.negative");
        }
        if (item.getAllocations().stream().allMatch(allocation -> allocation.getUnitCost() == unitCost)) {
            return OperationResult.success();
        }

        double costChange = deliveryCostSync.apply(storeId, deliveryId, Map.of(item.getEan(), unitCost));
        delivery.increaseTotalCost(costChange);
        delivery.addEvent(new Event(EventType.action, "DELIVERY_ITEM_PRICE_UPDATED", LocalDateTime.now()));
        deliveriesRepository.save(delivery);

        return OperationResult.success();
    }
}
