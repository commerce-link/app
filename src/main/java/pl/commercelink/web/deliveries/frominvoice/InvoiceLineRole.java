package pl.commercelink.web.deliveries.frominvoice;

/** What the operator says an invoice line is; a line left without an answer blocks the save. */
public enum InvoiceLineRole {
    PRODUCT, SHIPPING, PAYMENT, SKIP;

    static InvoiceLineRole of(String value) {
        for (InvoiceLineRole role : values()) {
            if (role.name().equalsIgnoreCase(value)) {
                return role;
            }
        }
        return null;
    }
}
