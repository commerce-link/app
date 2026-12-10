package pl.commercelink.warehouse.builtin;

import pl.commercelink.orders.FulfilmentStatus;
import pl.commercelink.warehouse.api.ItemCondition;

/**
 * @param sameEan the item carries one of the EANs of the order line it is offered for, whatever its category
 */
public record AvailableWarehouseItemDto(
        String itemId,
        String category,
        String name,
        String ean,
        String serialNo,
        int qty,
        FulfilmentStatus status,
        ItemCondition condition,
        boolean sameEan
) {

    static AvailableWarehouseItemDto from(WarehouseItem item, boolean sameEan) {
        return new AvailableWarehouseItemDto(
                item.getItemId(),
                item.getCategory(),
                item.getName(),
                item.getEan(),
                item.getSerialNo(),
                item.getQty(),
                item.getStatus(),
                item.getCondition(),
                sameEan
        );
    }
}
