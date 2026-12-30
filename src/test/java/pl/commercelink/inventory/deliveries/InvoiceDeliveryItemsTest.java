package pl.commercelink.inventory.deliveries;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class InvoiceDeliveryItemsTest {

    private static final String EAN = "5901234123457";

    @Test
    void productNobodyWaitsForBecomesStockOnly() {
        // given
        InvoiceDeliveryLine line = new InvoiceDeliveryLine("Monitor", EAN, "MON-1", 3, 410.5);

        // when
        List<DeliveryItem> items = InvoiceDeliveryItems.of(List.of(line), List.of());

        // then
        DeliveryItem item = items.getFirst();
        assertThat(item.getAllocations()).isEmpty();
        assertThat(item.getRequestedQty()).isEqualTo(3);
        assertThat(item.getWarehouseQtyAdjustment()).isEqualTo(3);
        assertThat(item.getUnitCost()).isEqualTo(410.5);
        assertThat(item.getMfn()).isEqualTo("MON-1");
    }

    @Test
    void lineCoversWaitingOrdersFirstAndSendsTheSurplusToStock() {
        // given
        Allocation first = allocation(AllocationType.Order, "order-1", "item-1", 2);
        Allocation second = allocation(AllocationType.Order, "order-2", "item-2", 1);
        DeliveryItem waiting = new DeliveryItem("Monitor", EAN, "OLD", 399, List.of(first, second));

        // when
        DeliveryItem item = InvoiceDeliveryItems.of(
                List.of(new InvoiceDeliveryLine("Monitor", EAN, "MON-1", 5, 410)), List.of(waiting)).getFirst();

        // then
        assertThat(item.getSelectedAllocations(AllocationType.Order)).containsExactly(first, second);
        assertThat(item.getMinQty()).isEqualTo(3);
        assertThat(item.getWarehouseQtyAdjustment()).isEqualTo(2);
        assertThat(item.getUnitCost()).isEqualTo(410);
    }

    @Test
    void orderItemLargerThanWhatIsLeftStaysInTheQueue() {
        // given
        Allocation large = allocation(AllocationType.Order, "order-1", "item-1", 4);
        Allocation small = allocation(AllocationType.Order, "order-2", "item-2", 2);
        DeliveryItem waiting = new DeliveryItem("Monitor", EAN, "OLD", 399, List.of(large, small));

        // when
        DeliveryItem item = InvoiceDeliveryItems.of(
                List.of(new InvoiceDeliveryLine("Monitor", EAN, "MON-1", 3, 410)), List.of(waiting)).getFirst();

        // then
        assertThat(item.getSelectedAllocations(AllocationType.Order)).containsExactly(small);
        assertThat(item.getUnselectedAllocations(AllocationType.Order)).containsExactly(large);
        assertThat(item.getWarehouseQtyAdjustment()).isEqualTo(1);
    }

    @Test
    void surplusGoesToTheWarehouseItemAlreadyWaiting() {
        // given
        Allocation order = allocation(AllocationType.Order, "order-1", "item-1", 2);
        Allocation restock = allocation(AllocationType.Warehouse, null, "wh-1", 10);
        DeliveryItem waiting = new DeliveryItem("Monitor", EAN, "OLD", 399, List.of(order, restock));

        // when
        DeliveryItem item = InvoiceDeliveryItems.of(
                List.of(new InvoiceDeliveryLine("Monitor", EAN, "MON-1", 5, 410)), List.of(waiting)).getFirst();

        // then
        assertThat(item.getSelectedAllocations(AllocationType.Warehouse)).containsExactly(restock);
        // the commit adds this to the waiting item's 10, which leaves the 3 pieces the invoice has beyond the order
        assertThat(item.getWarehouseQtyAdjustment()).isEqualTo(-7);
    }

    @Test
    void restockWishIsLeftAloneWhenTheInvoiceOnlyCoversOrders() {
        // given
        Allocation order = allocation(AllocationType.Order, "order-1", "item-1", 2);
        Allocation restock = allocation(AllocationType.Warehouse, null, "wh-1", 10);
        DeliveryItem waiting = new DeliveryItem("Monitor", EAN, "OLD", 399, List.of(order, restock));

        // when
        DeliveryItem item = InvoiceDeliveryItems.of(
                List.of(new InvoiceDeliveryLine("Monitor", EAN, "MON-1", 2, 410)), List.of(waiting)).getFirst();

        // then
        assertThat(item.getSelectedAllocations(AllocationType.Warehouse)).isEmpty();
        assertThat(item.getWarehouseQtyAdjustment()).isZero();
    }

    @Test
    void sameEanOnTwoLinesIsRefused() {
        // given
        List<InvoiceDeliveryLine> lines = List.of(new InvoiceDeliveryLine("Monitor", EAN, "MON-1", 1, 410),
                new InvoiceDeliveryLine("Monitor B", EAN, "MON-2", 1, 400));

        // when / then
        assertThrows(IllegalArgumentException.class, () -> InvoiceDeliveryItems.of(lines, List.of()));
    }

    private static Allocation allocation(AllocationType type, String orderId, String itemId, int qty) {
        Allocation allocation = new Allocation();
        allocation.setKey(new AllocationKey(orderId, itemId, "source"));
        allocation.setType(type);
        allocation.setEan(EAN);
        allocation.setQty(qty);
        allocation.setInAllocation(true);
        allocation.setSelected(true);
        return allocation;
    }
}
