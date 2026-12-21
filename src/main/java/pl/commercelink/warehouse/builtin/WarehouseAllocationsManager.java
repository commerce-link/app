package pl.commercelink.warehouse.builtin;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pl.commercelink.inventory.deliveries.Allocation;
import pl.commercelink.inventory.deliveries.AllocationType;
import pl.commercelink.inventory.deliveries.DeliveryItem;
import pl.commercelink.orders.FulfilmentStatus;
import pl.commercelink.orders.fulfilment.FulfilmentItem;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Component
public class WarehouseAllocationsManager {

    @Autowired
    private WarehouseItemFactory warehouseItemFactory;
    @Autowired
    private WarehouseRepository warehouseRepository;

    public List<Allocation> fetchAll(String storeId) {
        return warehouseRepository.findAll(storeId, FulfilmentStatus.Allocation)
                .stream()
                // claimed by a pending delivery: already being bought
                .filter(item -> !item.isClaimed())
                .map(Allocation::fromWarehouseItem)
                .collect(Collectors.toList());
    }

    public List<Allocation> fetchAll(String storeId, String deliveryId) {
        return warehouseRepository.findByDeliveryId(storeId, deliveryId)
                .stream()
                .map(Allocation::fromWarehouseItem)
                .collect(Collectors.toList());
    }

    /** The restock's items, in allocation at once; one without the codes "Skieruj do alokacji" requires stays New. */
    public List<WarehouseItem> create(String storeId, List<FulfilmentItem> items) {
        List<WarehouseItem> warehouseItems = items
                .stream()
                .filter(FulfilmentItem::isAccepted)
                .map(c -> createWarehouseItemFromFulfilmentItem(storeId, c))
                .collect(Collectors.toList());
        warehouseItems.stream()
                .filter(WarehouseItem::isReadyForAllocation)
                .forEach(WarehouseItem::markAsInAllocation);

        warehouseRepository.batchSave(warehouseItems);
        return warehouseItems;
    }

    public void schedule(String storeId, List<String> itemIds) {
        for (String itemId : itemIds) {
            WarehouseItem item = warehouseRepository.findById(storeId, itemId);
            if (item.isReadyForAllocation()) {
                item.markAsInAllocation();
                warehouseRepository.save(item);
            }
        }
    }

    public void commit(String storeId, String deliveryId, String provider, List<DeliveryItem> items) {
        for (DeliveryItem item : items) {
            commitAllocations(storeId, deliveryId, provider, item);
        }
    }

    /** Reserves the delivery's warehouse quantities before the supplier confirmed the purchase. */
    public void claim(String storeId, String deliveryId, String provider, List<DeliveryItem> items) {
        for (DeliveryItem item : items) {
            claimAllocations(storeId, deliveryId, provider, item);
        }
    }

    /** The supplier confirmed: only the status and the confirmed cost change, never the quantities. */
    public void markClaimedAsOrdered(String storeId, String deliveryId) {
        for (WarehouseItem item : warehouseRepository.findByDeliveryId(storeId, deliveryId)) {
            if (item.isClaimed()) {
                item.markAsOrdered(deliveryId, item.getCost());
                warehouseRepository.save(item);
            }
        }
    }

    /** Whether the item is currently reserved by a pending delivery's supplier purchase. */
    public boolean isClaimed(String storeId, String itemId) {
        WarehouseItem warehouseItem = warehouseRepository.findById(storeId, itemId);
        return warehouseItem != null && warehouseItem.isClaimed();
    }

    public boolean updateFulfilment(String storeId, String provider, String itemId, String ean, String mfn, double unitCost) {
        WarehouseItem warehouseItem = warehouseRepository.findById(storeId, itemId);
        if (warehouseItem == null || !warehouseItem.updateFulfilment(provider, ean, mfn, unitCost)) {
            return false;
        }

        warehouseRepository.save(warehouseItem);
        return true;
    }

    public void createOrdered(String storeId, String deliveryId, String provider, DeliveryItem item, int qty) {
        WarehouseItem warehouseItem = warehouseItemFactory.create(storeId, provider, item, qty);
        warehouseItem.markAsOrdered(deliveryId, item.getUnitCost());
        warehouseRepository.save(warehouseItem);
    }

    public void increaseQty(String storeId, String itemId, int amount) {
        WarehouseItem warehouseItem = warehouseRepository.findById(storeId, itemId);
        warehouseItem.setQty(warehouseItem.getQty() + amount);
        warehouseRepository.save(warehouseItem);
    }

    public int decreaseQty(String storeId, String itemId, int amount) {
        WarehouseItem warehouseItem = warehouseRepository.findById(storeId, itemId);
        int removed = Math.min(amount, warehouseItem.getQty());
        if (removed == warehouseItem.getQty()) {
            warehouseRepository.delete(warehouseItem);
        } else {
            warehouseItem.setQty(warehouseItem.getQty() - removed);
            warehouseRepository.save(warehouseItem);
        }
        return removed;
    }

    public void reassign(String storeId, String targetDeliveryId, List<Allocation> allocations) {
        for (Allocation allocation : allocations) {
            WarehouseItem warehouseItem = warehouseRepository.findById(storeId, allocation.getKey().getItemId());
            warehouseItem.setDeliveryId(targetDeliveryId);
            warehouseItem.setClaimedDeliveryId(targetDeliveryId);
            warehouseRepository.save(warehouseItem);
        }
    }

    public void remove(String storeId, String itemId) {
        WarehouseItem warehouseItem = warehouseRepository.findById(storeId, itemId);
        warehouseRepository.delete(warehouseItem);
    }

    public void release(String storeId, String deliveryId, String provider) {
        for (WarehouseItem item : warehouseRepository.findByDeliveryId(storeId, deliveryId)) {
            if (!item.hasOneOfTheStatuses(FulfilmentStatus.Ordered) && !item.isClaimed()) {
                continue;
            }
            int delta = item.getPurchaseClaimQty();
            if (delta > 0 && delta >= item.getQty()) {
                warehouseRepository.delete(item);
                continue;
            }
            item.setQty(item.getQty() - delta);
            if (item.getQty() <= 0) {
                warehouseRepository.delete(item);
                continue;
            }
            item.setPurchaseClaimQty(0);
            item.returnToAllocationPool(provider);
            warehouseRepository.save(item);
        }
    }

    public double updateUnitCosts(String storeId, String deliveryId, Map<String, Double> unitCostsByEan) {
        double delta = 0;
        for (WarehouseItem item : warehouseRepository.findByDeliveryId(storeId, deliveryId)) {
            Double confirmed = unitCostsByEan.get(item.getEan());
            if (confirmed == null) {
                continue;
            }
            double itemDelta = item.updateCost(confirmed);
            if (itemDelta == 0) {
                continue;
            }
            delta += itemDelta;
            warehouseRepository.save(item);
        }
        return delta;
    }

    private WarehouseItem createWarehouseItemFromFulfilmentItem(String storeId, FulfilmentItem item) {
        return warehouseItemFactory.create(storeId, item);
    }

    private void commitAllocations(String storeId, String deliveryId, String provider, DeliveryItem item) {
        Allocation allocation = item.getSelectedAllocations(AllocationType.Warehouse).stream()
                .findFirst()
                .orElse(null);

        int warehouseQtyAdjustment = item.getWarehouseQtyAdjustment();

        if (allocation != null) {
            updateExistingWarehouseItem(storeId, deliveryId, allocation, item.getUnitCost(), warehouseQtyAdjustment);
        } else if (warehouseQtyAdjustment > 0) {
            createNewWarehouseItem(storeId, deliveryId, provider, item);
        }
    }

    private void updateExistingWarehouseItem(String storeId, String deliveryId, Allocation allocation, double unitCost, int qtyAdjustment) {
        WarehouseItem warehouseItem = warehouseRepository.findById(storeId, allocation.getKey().getItemId());
        if (warehouseItem == null || !warehouseItem.hasOneOfTheStatuses(FulfilmentStatus.Allocation)) {
            return;
        }
        // an item claimed by another pending delivery is already being bought there - do not steal it
        if (warehouseItem.isClaimed() && !deliveryId.equals(warehouseItem.getClaimedDeliveryId())) {
            return;
        }
        warehouseItem.markAsOrdered(deliveryId, unitCost);
        warehouseItem.setPurchaseClaimQty(qtyAdjustment);
        if (qtyAdjustment != 0) {
            int newQty = warehouseItem.getQty() + qtyAdjustment;
            if (newQty > 0) {
                warehouseItem.setQty(newQty);
                warehouseRepository.save(warehouseItem);
            } else {
                warehouseRepository.delete(warehouseItem);
            }
        } else {
            warehouseRepository.save(warehouseItem);
        }
    }

    private void createNewWarehouseItem(String storeId, String deliveryId, String provider, DeliveryItem item) {
        WarehouseItem warehouseItem = warehouseItemFactory.create(storeId, provider, item);
        warehouseItem.markAsOrdered(deliveryId, item.getUnitCost());
        warehouseItem.setPurchaseClaimQty(warehouseItem.getQty());
        warehouseRepository.save(warehouseItem);
    }

    private void claimAllocations(String storeId, String deliveryId, String provider, DeliveryItem item) {
        Allocation allocation = item.getSelectedAllocations(AllocationType.Warehouse).stream()
                .findFirst()
                .orElse(null);

        int warehouseQtyAdjustment = item.getWarehouseQtyAdjustment();

        if (allocation != null) {
            claimExistingWarehouseItem(storeId, deliveryId, allocation, item.getUnitCost(), warehouseQtyAdjustment);
        } else if (warehouseQtyAdjustment > 0) {
            createClaimedWarehouseItem(storeId, deliveryId, provider, item);
        }
    }

    private void claimExistingWarehouseItem(String storeId, String deliveryId, Allocation allocation, double unitCost, int qtyAdjustment) {
        WarehouseItem warehouseItem = warehouseRepository.findById(storeId, allocation.getKey().getItemId());
        if (warehouseItem == null || !warehouseItem.hasOneOfTheStatuses(FulfilmentStatus.Allocation)) {
            return;
        }
        // an item claimed by another pending delivery is already being bought there - do not steal it
        if (warehouseItem.isClaimed() && !deliveryId.equals(warehouseItem.getClaimedDeliveryId())) {
            return;
        }
        warehouseItem.setCost(unitCost);
        warehouseItem.markAsClaimed(deliveryId);
        warehouseItem.setPurchaseClaimQty(qtyAdjustment);
        if (qtyAdjustment != 0) {
            int newQty = warehouseItem.getQty() + qtyAdjustment;
            if (newQty > 0) {
                warehouseItem.setQty(newQty);
                warehouseRepository.save(warehouseItem);
            } else {
                warehouseRepository.delete(warehouseItem);
            }
        } else {
            warehouseRepository.save(warehouseItem);
        }
    }

    private void createClaimedWarehouseItem(String storeId, String deliveryId, String provider, DeliveryItem item) {
        WarehouseItem warehouseItem = warehouseItemFactory.create(storeId, provider, item);
        warehouseItem.setCost(item.getUnitCost());
        warehouseItem.markAsClaimed(deliveryId);
        warehouseItem.setPurchaseClaimQty(warehouseItem.getQty());
        warehouseRepository.save(warehouseItem);
    }
}
