package pl.commercelink.products.priceimport;

import lombok.Getter;

/** A price file, or an import as a whole, refused with a message for the operator. */
@Getter
public class PriceFileException extends RuntimeException {

    private final String messageKey;
    private final Object[] arguments;

    public PriceFileException(String messageKey, Object... arguments) {
        super(messageKey);
        this.messageKey = messageKey;
        this.arguments = arguments;
    }
}
