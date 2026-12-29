package pl.commercelink.web.deliveries.frominvoice;

import java.util.Map;

/** waiting: pieces waiting for orders at the supplier by unified EAN. tax: the VAT multiplier of a delivery from it. */
public record SupplierHints(Map<String, Integer> waiting, String tax) {
}
