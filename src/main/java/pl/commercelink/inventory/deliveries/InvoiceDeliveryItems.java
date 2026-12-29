package pl.commercelink.inventory.deliveries;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static pl.commercelink.taxonomy.UnifiedProductIdentifiers.unifyEan;

/**
 * The items of a delivery created from an invoice. Goods already waiting in allocation at the supplier are the same
 * goods the invoice bills, so a line first covers them and only its surplus becomes new warehouse stock; left alone,
 * they would stay in the queue and be ordered a second time.
 */
final class InvoiceDeliveryItems {

    private InvoiceDeliveryItems() {
    }

    static List<DeliveryItem> of(List<InvoiceDeliveryLine> lines, List<DeliveryItem> waitingAtSupplier) {
        Map<String, DeliveryItem> waitingByEan = new HashMap<>();
        for (DeliveryItem waiting : waitingAtSupplier) {
            waitingByEan.putIfAbsent(unifyEan(waiting.getEan()), waiting);
        }
        List<DeliveryItem> items = new ArrayList<>();
        Set<String> eans = new HashSet<>();
        for (InvoiceDeliveryLine line : lines) {
            String ean = unifyEan(line.ean());
            // a delivery groups its lines by EAN, so the same product on two lines would show as one at the first price
            if (!eans.add(ean)) {
                throw new IllegalArgumentException("Two invoice lines name the same EAN: " + line.ean());
            }
            DeliveryItem waiting = waitingByEan.get(ean);
            items.add(waiting == null ? stockOnly(line) : covering(waiting, line));
        }
        return items;
    }

    private static DeliveryItem stockOnly(InvoiceDeliveryLine line) {
        DeliveryItem item = new DeliveryItem(line.name(), line.ean(), line.mfn(), line.unitCost(), List.of());
        item.setRequestedQty(line.qty());
        return item;
    }

    private static DeliveryItem covering(DeliveryItem waiting, InvoiceDeliveryLine line) {
        waiting.getAllocations().forEach(allocation -> allocation.setSelected(false));
        int left = line.qty();
        // an order item is ordered whole or not at all: one larger than what is left stays in the queue
        for (Allocation allocation : waiting.getOrderAllocations()) {
            if (allocation.getQty() <= left) {
                allocation.setSelected(true);
                left -= allocation.getQty();
            }
        }
        if (left > 0) {
            // the commit sets the first selected warehouse item to the surplus, or creates one when none waits
            waiting.getWarehouseAllocations().stream().findFirst().ifPresent(allocation -> allocation.setSelected(true));
        }
        waiting.setMfn(line.mfn());
        waiting.setRequestedQty(line.qty());
        waiting.updateUnitCost(line.unitCost());
        return waiting;
    }
}
