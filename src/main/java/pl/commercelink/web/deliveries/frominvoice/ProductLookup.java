package pl.commercelink.web.deliveries.frominvoice;

/** What is known about a typed EAN: name and manufacturer code to fill the row in; known=false when nothing is. */
public record ProductLookup(String ean, String mfn, String name, boolean known) {
}
