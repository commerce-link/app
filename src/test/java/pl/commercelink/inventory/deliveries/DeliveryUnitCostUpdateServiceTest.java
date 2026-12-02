package pl.commercelink.inventory.deliveries;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pl.commercelink.documents.Document;
import pl.commercelink.orders.event.Event;
import pl.commercelink.starter.util.OperationResult;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DeliveryUnitCostUpdateServiceTest {

    private static final String STORE_ID = "store-1";
    private static final String EAN = "1234567890123";

    @Mock
    private DeliveriesQueryService deliveriesQueryService;
    @Mock
    private DeliveriesRepository deliveriesRepository;
    @Mock
    private DeliveryCostSync deliveryCostSync;

    @InjectMocks
    private DeliveryUnitCostUpdateService deliveryUnitCostUpdateService;

    @Test
    void newPriceGoesToTheItemsOfTheProductAndChangesTheDeliveryCost() {
        // given
        Delivery delivery = delivery(
                orderAllocation("order-item-1", 2, 10.0),
                warehouseAllocation("warehouse-item-1", 3, 10.0, true));
        delivery.setTotalCost(50.0);
        when(deliveryCostSync.apply(STORE_ID, delivery.getDeliveryId(), Map.of(EAN, 12.5))).thenReturn(12.5);

        // when
        OperationResult<Void> result = deliveryUnitCostUpdateService.run(STORE_ID, delivery.getDeliveryId(), EAN, 12.5);

        // then
        assertThat(result.isSuccess()).isTrue();
        assertThat(delivery.getTotalCost()).isEqualTo(62.5);
        assertThat(delivery.getEvents()).extracting(Event::getName).contains("DELIVERY_ITEM_PRICE_UPDATED");
        verify(deliveriesRepository).save(delivery);
    }

    @Test
    void onlyTheProductWithTheGivenEanGetsTheNewPrice() {
        // given
        Allocation disk = warehouseAllocation("warehouse-item-1", 2, 10.0, true);
        Allocation fan = warehouseAllocation("warehouse-item-2", 3, 4.0, true);
        fan.setEan("5900000000002");
        Delivery delivery = delivery(disk, fan);
        delivery.setTotalCost(32.0);
        when(deliveryCostSync.apply(STORE_ID, delivery.getDeliveryId(), Map.of("5900000000002", 3.0))).thenReturn(-3.0);

        // when
        OperationResult<Void> result = deliveryUnitCostUpdateService.run(STORE_ID, delivery.getDeliveryId(), "5900000000002", 3.0);

        // then
        assertThat(result.isSuccess()).isTrue();
        assertThat(delivery.getTotalCost()).isEqualTo(29.0);
    }

    @Test
    void aReceivedDeliveryKeepsItsPrices() {
        // given
        Delivery delivery = delivery(warehouseAllocation("warehouse-item-1", 2, 10.0, true));
        delivery.setReceivedAt(LocalDateTime.now());

        // when
        OperationResult<Void> result = deliveryUnitCostUpdateService.run(STORE_ID, delivery.getDeliveryId(), EAN, 12.0);

        // then
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getMessage()).isEqualTo("error.message.delivery.price.not.editable");
        verifyNoInteractions(deliveryCostSync, deliveriesRepository);
    }

    @Test
    void aDeliveryWithDocumentsKeepsItsPrices() {
        // given
        Delivery delivery = delivery(warehouseAllocation("warehouse-item-1", 2, 10.0, true));
        delivery.getDocuments().add(new Document());

        // when
        OperationResult<Void> result = deliveryUnitCostUpdateService.run(STORE_ID, delivery.getDeliveryId(), EAN, 12.0);

        // then
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getMessage()).isEqualTo("error.message.delivery.price.not.editable");
        verifyNoInteractions(deliveryCostSync, deliveriesRepository);
    }

    @Test
    void aProductWithAReceivedPieceKeepsItsPrice() {
        // given
        Delivery delivery = delivery(
                warehouseAllocation("warehouse-item-1", 1, 10.0, false),
                warehouseAllocation("warehouse-item-2", 3, 10.0, true));

        // when
        OperationResult<Void> result = deliveryUnitCostUpdateService.run(STORE_ID, delivery.getDeliveryId(), EAN, 12.0);

        // then
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getMessage()).isEqualTo("error.message.delivery.price.received");
        verifyNoInteractions(deliveryCostSync, deliveriesRepository);
    }

    @Test
    void aProductTheDeliveryDoesNotHaveIsRefused() {
        // given
        Delivery delivery = delivery(warehouseAllocation("warehouse-item-1", 2, 10.0, true));

        // when
        OperationResult<Void> result = deliveryUnitCostUpdateService.run(STORE_ID, delivery.getDeliveryId(), "5909999999999", 12.0);

        // then
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getMessage()).isEqualTo("error.message.delivery.qty.item.not.found");
        verifyNoInteractions(deliveryCostSync, deliveriesRepository);
    }

    @Test
    void aNegativePriceIsRefused() {
        // given
        Delivery delivery = delivery(warehouseAllocation("warehouse-item-1", 2, 10.0, true));

        // when
        OperationResult<Void> result = deliveryUnitCostUpdateService.run(STORE_ID, delivery.getDeliveryId(), EAN, -1.0);

        // then
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getMessage()).isEqualTo("error.message.delivery.price.negative");
        verifyNoInteractions(deliveryCostSync, deliveriesRepository);
    }

    @Test
    void theSamePriceChangesNothing() {
        // given
        Delivery delivery = delivery(warehouseAllocation("warehouse-item-1", 2, 10.0, true));

        // when
        OperationResult<Void> result = deliveryUnitCostUpdateService.run(STORE_ID, delivery.getDeliveryId(), EAN, 10.0);

        // then
        assertThat(result.isSuccess()).isTrue();
        verifyNoInteractions(deliveryCostSync, deliveriesRepository);
    }

    @Test
    void oneSharedPriceReplacesDifferentPricesOfTheSameProduct() {
        // given
        Delivery delivery = delivery(
                warehouseAllocation("warehouse-item-1", 1, 10.0, true),
                warehouseAllocation("warehouse-item-2", 1, 20.0, true));
        delivery.setTotalCost(30.0);
        when(deliveryCostSync.apply(STORE_ID, delivery.getDeliveryId(), Map.of(EAN, 10.0))).thenReturn(-10.0);

        // when
        OperationResult<Void> result = deliveryUnitCostUpdateService.run(STORE_ID, delivery.getDeliveryId(), EAN, 10.0);

        // then
        assertThat(result.isSuccess()).isTrue();
        assertThat(delivery.getTotalCost()).isEqualTo(20.0);
        verify(deliveriesRepository).save(delivery);
    }

    private Delivery delivery(Allocation... allocations) {
        Delivery delivery = new Delivery(STORE_ID, "EXT-1", "TechData");
        delivery.setAllocations(List.of(allocations));
        delivery.setItems(DeliveryItem.groupAndUnify(List.of(allocations)));
        when(deliveriesQueryService.fetchDeliveryWithAllocations(STORE_ID, delivery.getDeliveryId())).thenReturn(delivery);
        return delivery;
    }

    private Allocation orderAllocation(String itemId, int qty, double unitCost) {
        Allocation allocation = allocation(AllocationType.Order, "order-1", itemId, qty, unitCost);
        allocation.setInAllocation(true);
        return allocation;
    }

    private Allocation warehouseAllocation(String itemId, int qty, double unitCost, boolean inAllocation) {
        Allocation allocation = allocation(AllocationType.Warehouse, null, itemId, qty, unitCost);
        allocation.setInAllocation(inAllocation);
        return allocation;
    }

    private Allocation allocation(AllocationType type, String orderId, String itemId, int qty, double unitCost) {
        Allocation allocation = new Allocation();
        allocation.setKey(new AllocationKey(orderId, itemId, "Warehouse"));
        allocation.setType(type);
        allocation.setMfn("MFN-1");
        allocation.setEan(EAN);
        allocation.setQty(qty);
        allocation.setUnitCost(unitCost);
        return allocation;
    }
}
