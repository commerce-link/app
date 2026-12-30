package pl.commercelink.products.priceimport;

import com.amazonaws.services.dynamodbv2.model.ConditionalCheckFailedException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import pl.commercelink.products.CategoryDefinition;
import pl.commercelink.products.CategoryDefinitionType;
import pl.commercelink.products.Product;
import pl.commercelink.products.ProductCatalog;
import pl.commercelink.products.ProductRepository;
import pl.commercelink.products.information.StorePimAliases;
import pl.commercelink.stores.Store;

import java.util.List;

/** Minimum and maximum gross prices of a catalog's products, downloaded and set in bulk from a CSV file. */
@Slf4j
@Service
@RequiredArgsConstructor
public class PriceImportService {

    /** The products are saved one by one within the operator's request, which must end before it is cut off. */
    public static final int MAX_CHANGES = 3000;

    private final ProductRepository productRepository;
    private final StorePimAliases aliases;
    private final PriceImportHistory history;

    /** @param importId null when the prices were saved but the import could not be recorded */
    public record Outcome(PriceImportRun run, String importId) {
    }

    /** @param all also the products with nothing set */
    public byte[] currentPrices(ProductCatalog catalog, boolean all) {
        List<Product> products = catalog.getCategories().stream()
                .filter(category -> !category.hasType(CategoryDefinitionType.Dynamic))
                .map(CategoryDefinition::getCategoryId)
                .flatMap(categoryId -> productRepository.findAll(categoryId).stream())
                .filter(product -> StringUtils.isNotBlank(product.getPimId()))
                .filter(product -> all || PriceValues.of(product).isAnySet())
                .toList();
        return PriceFile.write(products);
    }

    public List<PriceImportLine> preview(Store store, ProductCatalog catalog, List<PriceFileRow> rows) {
        return evaluate(store, catalog, rows).stream().map(PriceImportEvaluation.Evaluated::line).toList();
    }

    /** Evaluates the rows again, on the products as they are now, and saves the ones that change something. */
    public Outcome confirm(Store store, ProductCatalog catalog, String fileName, List<PriceFileRow> rows) {
        List<PriceImportEvaluation.Evaluated> evaluated = evaluate(store, catalog, rows);
        long changes = evaluated.stream()
                .filter(row -> row.line().status() == PriceImportLine.Status.CHANGED)
                .count();
        if (changes == 0) {
            throw new PriceFileException("catalog.prices.error.nothing");
        }
        if (changes > MAX_CHANGES) {
            throw new PriceFileException("catalog.prices.error.tooMany", changes, MAX_CHANGES);
        }
        PriceImportRun run = PriceImportRun.of(fileName, evaluated.stream().map(this::save).toList());
        return new Outcome(run, record(store.getStoreId(), catalog.getCatalogId(), run));
    }

    private List<PriceImportEvaluation.Evaluated> evaluate(Store store, ProductCatalog catalog, List<PriceFileRow> rows) {
        return new PriceImportEvaluation(productRepository, aliases, store, catalog).evaluate(rows);
    }

    private PriceImportLine save(PriceImportEvaluation.Evaluated evaluated) {
        PriceImportLine line = evaluated.line();
        if (line.status() != PriceImportLine.Status.CHANGED) {
            return line;
        }
        Product product = evaluated.product();
        line.next().applyTo(product);
        try {
            productRepository.save(product);
            return line;
        } catch (ConditionalCheckFailedException e) {
            log.warn("Price import skipped product {}: it was changed meanwhile", product.getProductId());
            return line.rejected(PriceImportRejection.CHANGED_MEANWHILE);
        } catch (RuntimeException e) {
            log.error("Price import could not save product {}", product.getProductId(), e);
            return line.rejected(PriceImportRejection.SAVE_FAILED);
        }
    }

    private String record(String storeId, String catalogId, PriceImportRun run) {
        try {
            return history.save(storeId, catalogId, run);
        } catch (RuntimeException e) {
            log.error("Prices of catalog {} of store {} were imported but the import could not be recorded",
                    catalogId, storeId, e);
            return null;
        }
    }
}
