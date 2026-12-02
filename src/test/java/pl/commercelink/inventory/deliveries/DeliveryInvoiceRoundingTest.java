package pl.commercelink.inventory.deliveries;

import org.junit.jupiter.api.Test;
import pl.commercelink.orders.OrderItem;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DeliveryInvoiceRoundingTest {

    @Test
    void grossOfSingleLineDeliveryEqualsInvoice() {
        // given
        Delivery delivery = delivery(0.0, allocation("A", 100.02, 1));

        // when
        double gross = delivery.getTotalCostGross();

        // then
        assertEquals(123.02, gross);
    }

    @Test
    void grossOfTwoLinesEqualsInvoiceWithVatRoundedPerLine() {
        // given
        Delivery delivery = delivery(0.0, allocation("A", 100.02, 1), allocation("B", 100.02, 1));
        double invoiceGross = 123.02 + 123.02;

        // when
        double gross = delivery.getTotalCostGross();

        // then
        assertEquals(invoiceGross, gross);
    }

    @Test
    void grossOfTwoLinesEqualsInvoiceWithVatFromSum() {
        // given
        Delivery delivery = delivery(0.0, allocation("A", 100.02, 1), allocation("B", 100.02, 1));
        double invoiceGross = 246.05;

        // when
        double gross = delivery.getTotalCostGross();

        // then
        assertEquals(invoiceGross, gross);
    }

    @Test
    void grossOfProductAndShippingEqualsInvoiceWithVatRoundedPerLine() {
        // given
        Delivery delivery = delivery(10.02, allocation("A", 100.02, 1));
        double invoiceGross = 123.02 + 12.32;

        // when
        double gross = delivery.getTotalCostGross();

        // then
        assertEquals(invoiceGross, gross);
    }

    @Test
    void netOfGrossPricedInvoiceLineSurvivesUnitPrice() {
        // given
        double invoiceLineNet = 243.88;
        double unitNetFromInvoice = Math.round(invoiceLineNet / 3 * 100.0) / 100.0;
        Delivery delivery = delivery(0.0, allocation("A", unitNetFromInvoice, 3));

        // when
        double net = delivery.getTotalCost();

        // then
        assertEquals(invoiceLineNet, net);
    }

    @Test
    void grossOfGrossPricedInvoiceLineSurvivesUnitPrice() {
        // given
        double invoiceLineNet = 243.88;
        double invoiceLineGross = 299.97;
        double unitNetFromInvoice = Math.round(invoiceLineNet / 3 * 100.0) / 100.0;
        Delivery delivery = delivery(0.0, allocation("A", unitNetFromInvoice, 3));

        // when
        double gross = delivery.getTotalCostGross();

        // then
        assertEquals(invoiceLineGross, gross);
    }

    @Test
    void costSyncDeltaKeepsTotalEqualToRecomputedTotal() {
        // given
        Delivery delivery = new Delivery("store", "EXT-1", "Supplier", null, 15.00, 0.0, 0, 1.23);
        OrderItem item = new OrderItem();
        item.setCost(81.30);
        item.setQty(3);
        delivery.increaseTotalCost(item.getCost() * item.getQty());

        // when
        delivery.increaseTotalCost(item.updateCost(81.29));

        // then
        assertEquals(258.87, delivery.getTotalCost());
    }

    private static Delivery delivery(double shippingCost, Allocation... allocations) {
        Delivery delivery = new Delivery("store", "EXT-1", "Supplier", null, shippingCost, 0.0, 0, 1.23);
        delivery.recomputeTotalCost(List.of(allocations));
        return delivery;
    }

    private static Allocation allocation(String ean, double unitCost, int qty) {
        Allocation allocation = new Allocation();
        allocation.setType(AllocationType.Warehouse);
        allocation.setEan(ean);
        allocation.setUnitCost(unitCost);
        allocation.setQty(qty);
        return allocation;
    }
}
