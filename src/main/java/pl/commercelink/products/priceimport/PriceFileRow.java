package pl.commercelink.products.priceimport;

/** One row of an uploaded price file as it was typed; {@code line} is its line in the file. */
public record PriceFileRow(int line, String categoryId, String pimId, String minGrossPrice, String maxGrossPrice,
                           String maxGrossSuppliers) {
}
