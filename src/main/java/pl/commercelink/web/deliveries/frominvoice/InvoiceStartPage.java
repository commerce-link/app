package pl.commercelink.web.deliveries.frominvoice;

import java.util.List;

/**
 * Step 1 of "Utwórz dostawę z faktury": which invoice. candidates: the invoices of a supplier order number that has
 * several.
 */
public record InvoiceStartPage(boolean invoicingConnected, String by, String ref, List<Candidate> candidates) {

    public record Candidate(String invoiceId, String number, String seller, String gross) {
    }
}
