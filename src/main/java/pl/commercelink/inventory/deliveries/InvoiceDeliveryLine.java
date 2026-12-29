package pl.commercelink.inventory.deliveries;

/** One product of a delivery created from an invoice: the operator's product, with the invoice line's quantity and price. */
public record InvoiceDeliveryLine(String name, String ean, String mfn, int qty, double unitCost) {
}
