package pl.commercelink.inventory.deliveries;

import pl.commercelink.invoicing.api.Invoice;

import java.time.LocalDate;
import java.util.List;

public record InvoiceDeliveryRequest(String provider, String externalDeliveryId, LocalDate estimatedDeliveryAt,
                                     double tax, int paymentTerms, double shippingCost, double paymentCost,
                                     List<InvoiceDeliveryLine> lines, Invoice invoice) {
}
