package pl.commercelink.products.priceimport;

/**
 * What the import does with one product of a row. {@code previous} is null when the row names no product, and
 * {@code next} is set only for a change; a row without both a change and a rejection leaves the product as it is.
 */
public record PriceImportLine(PriceFileRow row, String productId, String productName, PriceValues previous,
                              PriceValues next, PriceImportRejection rejection) {

    public enum Status {
        CHANGED("changed", "is-ok"),
        REJECTED("rejected", "is-warn"),
        UNCHANGED("unchanged", "is-neutral");

        private final String filter;
        private final String tone;

        Status(String filter, String tone) {
            this.filter = filter;
            this.tone = tone;
        }

        public String filter() {
            return filter;
        }

        public String tone() {
            return tone;
        }
    }

    PriceImportLine rejected(PriceImportRejection reason) {
        return new PriceImportLine(row, productId, productName, previous, null, reason);
    }

    public Status status() {
        if (rejection != null) {
            return Status.REJECTED;
        }
        return next == null ? Status.UNCHANGED : Status.CHANGED;
    }
}
