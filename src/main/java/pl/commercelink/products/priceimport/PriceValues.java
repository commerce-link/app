package pl.commercelink.products.priceimport;

import org.apache.commons.lang3.StringUtils;
import pl.commercelink.products.Product;

/** The three fields of a product a price import sets; 0 means no limit, no suppliers an empty text. */
public record PriceValues(int minGrossPrice, int maxGrossPrice, String maxGrossSuppliers) {

    static PriceValues of(Product product) {
        return new PriceValues(product.getSuggestedRetailPrice(), product.getMaxRetailPrice(),
                StringUtils.defaultString(product.getMaxRetailPriceSuppliers()));
    }

    boolean isAnySet() {
        return minGrossPrice > 0 || maxGrossPrice > 0 || StringUtils.isNotBlank(maxGrossSuppliers);
    }

    void applyTo(Product product) {
        product.setSuggestedRetailPrice(minGrossPrice);
        product.setMaxRetailPrice(maxGrossPrice);
        product.setMaxRetailPriceSuppliers(StringUtils.trimToNull(maxGrossSuppliers));
    }
}
