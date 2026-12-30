package pl.commercelink.web.deliveries.frominvoice;

import pl.commercelink.inventory.supplier.SupplierLabelMap;

import java.util.List;

/**
 * The panel of "Utwórz dostawę z faktury". invoiceUrl: only a web address (or null). lines: the invoice as it reads,
 * for reference next to the fields. suppliers: the store's connections to choose from. supplierSuggested: the chosen
 * one was put there by the page, from the invoice's seller. supplierTax: the VAT multiplier a delivery from the chosen
 * supplier starts with, so the script can tell a value the operator typed from one to replace when the supplier
 * changes. waitingJson: pieces waiting for orders at the chosen supplier by EAN, for the row hints.
 * currency: the one the lines' prices are in. foreignCurrency: the invoice's own when it differs (its lines come
 * already converted), else null. sameNumber: the supplier's delivery that already has this order number, or null.
 * invoiceTotal: what the summary compares the delivery with, or null for an invoice without a total.
 */
public record InvoiceDeliveryPage(String invoiceId, String invoiceNumber, String invoiceUrl, String seller,
                                  List<SupplierLabelMap.Option> suppliers, boolean supplierSuggested,
                                  String supplierTax, List<InvoiceLine> lines, String action, String startHref,
                                  String waitingJson, String currency, String foreignCurrency,
                                  SameNumber sameNumber, InvoiceTotal invoiceTotal) {

    public record InvoiceLine(int no, String name, int qty, String net) {
    }

    /** orderedAt: the day as shown, or null for a delivery without one. */
    public record SameNumber(String deliveryId, String shortId, String orderedAt, String href) {
    }

    /**
     * The invoice's net total in the currency of the lines. roundingPerPiece: how far one piece's price may be off only
     * because it is rounded to whole cents, so such a difference is not reported as one.
     */
    public record InvoiceTotal(double net, String text, double roundingPerPiece) {
    }
}
