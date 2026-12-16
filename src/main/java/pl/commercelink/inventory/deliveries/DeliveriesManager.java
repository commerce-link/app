package pl.commercelink.inventory.deliveries;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pl.commercelink.orders.FulfilmentStatus;
import pl.commercelink.orders.OrderItemsRepository;
import pl.commercelink.orders.OrderStatus;
import pl.commercelink.orders.OrdersRepository;
import pl.commercelink.orders.event.Event;
import pl.commercelink.orders.event.EventType;
import pl.commercelink.orders.notifications.OrderNotificationsEventPublisher;
import pl.commercelink.starter.util.OperationResult;
import pl.commercelink.warehouse.builtin.WarehouseAllocationsManager;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

@Component
public class DeliveriesManager {

    @Autowired
    private OrdersRepository ordersRepository;
    @Autowired
    private OrderItemsRepository orderItemsRepository;
    @Autowired
    private OrderNotificationsEventPublisher notificationEventPublisher;
    @Autowired
    private DeliveriesRepository deliveriesRepository;
    @Autowired
    private OrderAllocationsManager orderAllocationsManager;
    @Autowired
    private WarehouseAllocationsManager warehouseAllocationsManager;
    @Autowired
    private DropshipItemLookup dropshipItemLookup;

    public void deleteAllocations(String storeId, String deliveryId, List<Allocation> allocations) {
        List<Allocation> active = allocations.stream().filter(Allocation::isInAllocation).toList();
        if (active.isEmpty()) {
            return;
        }

        double totalRemovedCost = 0;

        for (Allocation allocation : active) {
            if (allocation.getType() == AllocationType.Warehouse) {
                warehouseAllocationsManager.remove(storeId, allocation.getKey().getItemId());
                totalRemovedCost += allocation.getTotalCost();
            } else if (allocation.getType() == AllocationType.Order) {
                // this delivery owns the claim on its own items, so it may give them back: on a failed
                // purchase this is the operator's only way out of a delivery they do not want to retry
                boolean removed = orderAllocationsManager.remove(
                        storeId, allocation.getKey().getOrderId(), allocation.getKey().getItemId(), deliveryId);
                if (removed) {
                    totalRemovedCost += allocation.getTotalCost();
                }
            }
        }

        Delivery delivery = deliveriesRepository.findById(storeId, deliveryId);
        delivery.decreaseTotalCost(totalRemovedCost);
        deliveriesRepository.save(delivery);
    }

    public void reassignAllocations(
            String storeId,
            String sourceDeliveryId,
            String targetDeliveryId,
            List<Allocation> orderAllocations,
            List<Allocation> warehouseAllocations
    ) {
        if (sourceDeliveryId.equals(targetDeliveryId) || (orderAllocations.isEmpty() && warehouseAllocations.isEmpty())) {
            return;
        }

        Delivery source = deliveriesRepository.findById(storeId, sourceDeliveryId);
        Delivery target = deliveriesRepository.findById(storeId, targetDeliveryId);

        transferCostAndAllocations(storeId, source, target, orderAllocations, warehouseAllocations);
    }

    public void splitAllocations(
            String storeId,
            String deliveryId,
            String externalDeliveryId,
            LocalDate estimatedDeliveryAt,
            List<Allocation> orderAllocations,
            List<Allocation> warehouseAllocations
    ) {
        if (orderAllocations.isEmpty() && warehouseAllocations.isEmpty()) {
            return;
        }

        var source = deliveriesRepository.findById(storeId, deliveryId);
        var target = new Delivery(
                storeId,
                externalDeliveryId,
                source.getProvider(),
                estimatedDeliveryAt,
                0,
                0,
                source.getPaymentTerms(),
                source.getTax()
        );
        target.setConnectionMode(source.getConnectionMode());
        target.setType(DeliveryType.WAREHOUSE);
        if (source.isAwaitingApproval() || source.isOrderFailed() || source.isOrderDispatched()) {
            target.setOrderStatus(source.getOrderStatus());
            target.setPurchaseRef(UUID.randomUUID().toString());
            target.setDeliveryAddressId(source.getDeliveryAddressId());
            target.setOrderErrorMessage(source.getOrderErrorMessage());
            target.setSupplierOrderChoices(new HashMap<>(source.getSupplierOrderChoices()));
            target.setSupplierOrderChoicesLabel(source.getSupplierOrderChoicesLabel());
        }

        transferCostAndAllocations(storeId, source, target, orderAllocations, warehouseAllocations);
    }

    private void transferCostAndAllocations(
            String storeId,
            Delivery source,
            Delivery target,
            List<Allocation> orderAllocations,
            List<Allocation> warehouseAllocations
    ) {
        double totalMovedCost = computeMovedCost(orderAllocations, warehouseAllocations);

        source.validateSplittablePayment();

        source.decreaseTotalCost(totalMovedCost);
        target.increaseTotalCost(totalMovedCost);

        target.transferPaymentFrom(source, totalMovedCost);

        deliveriesRepository.save(source);
        deliveriesRepository.save(target);

        orderAllocationsManager.reassign(target.getDeliveryId(), orderAllocations);
        warehouseAllocationsManager.reassign(storeId, target.getDeliveryId(), warehouseAllocations);
    }

    private double computeMovedCost(List<Allocation> orderAllocations, List<Allocation> warehouseAllocations) {
        return Stream.concat(orderAllocations.stream(), warehouseAllocations.stream())
                .mapToDouble(Allocation::getTotalCost)
                .sum();
    }

    public OperationResult<String> changeExternalDeliveryId(String storeId, String deliveryId, String externalDeliveryId) {
        Delivery delivery = deliveriesRepository.findById(storeId, deliveryId);
        if (delivery == null || !delivery.canChangeExternalDeliveryId()) {
            return OperationResult.failure("deliveries.details.number.error.locked");
        }
        if (StringUtils.isBlank(externalDeliveryId)) {
            return OperationResult.failure("deliveries.details.number.error.blank");
        }
        delivery.setExternalDeliveryId(externalDeliveryId.trim());
        delivery.addEvent(new Event(EventType.action, "DELIVERY_UPDATED", LocalDateTime.now()));
        deliveriesRepository.save(delivery);
        return OperationResult.success(deliveryId);
    }

    public void updateDelivery(Delivery updatedDelivery) {
        Delivery existingDelivery = deliveriesRepository.findById(updatedDelivery.getStoreId(), updatedDelivery.getDeliveryId());

        boolean isDeliveryDelayed = updatedDelivery.getEstimatedDeliveryAt() != null
                && existingDelivery.getEstimatedDeliveryAt() != null
                && updatedDelivery.getEstimatedDeliveryAt().isAfter(existingDelivery.getEstimatedDeliveryAt());

        existingDelivery.setEstimatedDeliveryAt(updatedDelivery.getEstimatedDeliveryAt());
        existingDelivery.updateShippingCost(updatedDelivery.getShippingCost());
        existingDelivery.updatePaymentCost(updatedDelivery.getPaymentCost());
        existingDelivery.setTax(updatedDelivery.getTax());
        existingDelivery.setPaymentTerms(updatedDelivery.getPaymentTerms());
        existingDelivery.setComment(updatedDelivery.getComment());
        existingDelivery.addEvent(new Event(EventType.action, "DELIVERY_UPDATED", LocalDateTime.now()));

        existingDelivery.recomputePaid();

        if (isDeliveryDelayed) {
            updateAssociatedOrdersForDeliveryChange(existingDelivery.getStoreId(), existingDelivery);
            existingDelivery.addEvent(new Event(EventType.action, "DELIVERY_DELAYED", LocalDateTime.now()));
        }

        deliveriesRepository.save(existingDelivery);
    }

    private void updateAssociatedOrdersForDeliveryChange(String storeId, Delivery delivery) {
        List<String> orderIds = orderItemsRepository.findByDeliveryIdAndStatuses(
                delivery.getDeliveryId(), Collections.singletonList(FulfilmentStatus.Ordered));

        orderIds.stream()
                .map(orderId -> ordersRepository.findById(storeId, orderId))
                .filter(order -> !order.hasOneOfStatuses(OrderStatus.Completed, OrderStatus.Cancelled))
                .forEach(order -> {
                    LocalDate oldAssemblyDate = order.getEstimatedAssemblyAt();
                    // Whether the realization days apply is a property of the whole order, not of the
                    // delivery whose date just moved: the order may have another leg through our warehouse.
                    boolean shippedBySupplier = dropshipItemLookup.isEntirelyDropship(
                            storeId, orderItemsRepository.findByOrderId(order.getOrderId()));
                    LocalDate newAssemblyDate = order.updateEstimatedAssemblyAt(
                            delivery.getEstimatedDeliveryAt(), shippedBySupplier
                    );

                    if (oldAssemblyDate != null && !Objects.equals(oldAssemblyDate, newAssemblyDate)) {
                        notificationEventPublisher.publishAssemblyDateChanged(order, oldAssemblyDate);
                    }

                    ordersRepository.save(order);
                });
    }
}
