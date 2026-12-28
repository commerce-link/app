package pl.commercelink.products.priceimport;

/** Why a row was not imported. The names are stored in the import history and are message keys. */
public enum PriceImportRejection {
    MISSING_ID,
    UNKNOWN_CATEGORY,
    AUTOMATIC_CATEGORY,
    UNKNOWN_PRODUCT,
    REPEATED,
    INVALID_PRICE,
    UNKNOWN_SUPPLIER,
    MIN_ABOVE_MAX,
    PRICE_REQUIRED,
    CHANGED_MEANWHILE,
    SAVE_FAILED
}
