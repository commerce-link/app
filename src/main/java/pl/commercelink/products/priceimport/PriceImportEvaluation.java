package pl.commercelink.products.priceimport;

import org.apache.commons.lang3.StringUtils;
import pl.commercelink.inventory.supplier.SupplierLabels;
import pl.commercelink.inventory.supplier.SupplierRegistry;
import pl.commercelink.products.CategoryDefinition;
import pl.commercelink.products.CategoryDefinitionType;
import pl.commercelink.products.Product;
import pl.commercelink.products.ProductAvailabilityType;
import pl.commercelink.products.ProductCatalog;
import pl.commercelink.products.ProductRepository;
import pl.commercelink.products.information.StorePimAliases;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoreSupplierConnection;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Decides for one file what each of its rows does to the catalog's products as they are now; it changes nothing. */
class PriceImportEvaluation {

    /** Whole zlotys; cents only when they are zero. */
    private static final Pattern PRICE = Pattern.compile("(\\d{1,9})(?:[.,]0{1,2})?");

    record Evaluated(PriceImportLine line, Product product) {
    }

    private record Resolved(PriceFileRow row, List<Product> products, PriceImportRejection rejection) {
    }

    private final ProductRepository productRepository;
    private final StorePimAliases aliases;
    private final String storeId;
    private final Map<String, CategoryDefinition> categories;
    /** Identities by what the operator may call them, lower-cased: the identity itself or its name in the panel. */
    private final Map<String, String> supplierIdentities = new HashMap<>();
    private final Map<String, Map<String, List<Product>>> productsByCategory = new HashMap<>();
    private Map<String, String> sourceOrCloneIds;

    PriceImportEvaluation(ProductRepository productRepository, StorePimAliases aliases, Store store, ProductCatalog catalog) {
        this.productRepository = productRepository;
        this.aliases = aliases;
        this.storeId = store.getStoreId();
        this.categories = catalog.getCategories().stream()
                .collect(Collectors.toMap(CategoryDefinition::getCategoryId, Function.identity(), (first, second) -> first));
        List<StoreSupplierConnection> connections = store.getSupplierConnections();
        connections.forEach(connection ->
                supplierIdentities.put(lowerCase(SupplierLabels.labelOf(connection)), connection.getSupplierName()));
        connections.forEach(connection ->
                supplierIdentities.put(lowerCase(connection.getSupplierName()), connection.getSupplierName()));
        supplierIdentities.put(lowerCase(SupplierRegistry.WAREHOUSE), SupplierRegistry.WAREHOUSE);
    }

    List<Evaluated> evaluate(List<PriceFileRow> rows) {
        List<Resolved> resolved = rows.stream().map(this::resolve).toList();
        // Counted by product, not by the typed id: a source and its clone may name the same one.
        Map<String, Long> rowsPerProduct = resolved.stream()
                .flatMap(row -> row.products().stream())
                .collect(Collectors.groupingBy(Product::getProductId, Collectors.counting()));
        List<Evaluated> evaluated = new ArrayList<>();
        for (Resolved row : resolved) {
            if (row.rejection() != null) {
                evaluated.add(new Evaluated(new PriceImportLine(row.row(), null, null, null, null, row.rejection()), null));
            }
            List<Evaluated> ofRow = row.products().stream()
                    .map(product -> new Evaluated(evaluate(row.row(), product), product))
                    .toList();
            boolean repeated = row.products().stream()
                    .anyMatch(product -> rowsPerProduct.get(product.getProductId()) > 1);
            evaluated.addAll(repeated ? List.of(repeated(ofRow)) : ofRow);
        }
        return evaluated;
    }

    /**
     * Which of the rows naming a product is meant is unknown, so none of them changes it. One that repeats what a
     * product already holds is no mistake: the download has a row for each of the products sharing a pim id.
     */
    private static Evaluated repeated(List<Evaluated> ofRow) {
        return ofRow.stream()
                .filter(evaluated -> evaluated.line().status() == PriceImportLine.Status.UNCHANGED)
                .findFirst()
                .orElseGet(() -> new Evaluated(ofRow.get(0).line().rejected(PriceImportRejection.REPEATED),
                        ofRow.get(0).product()));
    }

    private Resolved resolve(PriceFileRow row) {
        if (row.categoryId().isEmpty() || row.pimId().isEmpty()) {
            return new Resolved(row, List.of(), PriceImportRejection.MISSING_ID);
        }
        CategoryDefinition category = categories.get(row.categoryId());
        if (category == null) {
            return new Resolved(row, List.of(), PriceImportRejection.UNKNOWN_CATEGORY);
        }
        if (category.hasType(CategoryDefinitionType.Dynamic)) {
            return new Resolved(row, List.of(), PriceImportRejection.AUTOMATIC_CATEGORY);
        }
        List<Product> products = productsOf(category.getCategoryId(), row.pimId());
        return new Resolved(row, products, products.isEmpty() ? PriceImportRejection.UNKNOWN_PRODUCT : null);
    }

    private List<Product> productsOf(String categoryId, String pimId) {
        Map<String, List<Product>> products = productsByCategory.computeIfAbsent(categoryId,
                id -> productRepository.findAll(id).stream()
                        .filter(product -> StringUtils.isNotBlank(product.getPimId()))
                        .collect(Collectors.groupingBy(Product::getPimId)));
        List<Product> exact = products.get(pimId);
        if (exact != null) {
            return exact;
        }
        String alias = sourceOrCloneIds().get(pimId);
        return alias == null ? List.of() : products.getOrDefault(alias, List.of());
    }

    private Map<String, String> sourceOrCloneIds() {
        if (sourceOrCloneIds == null) {
            sourceOrCloneIds = new HashMap<>();
            aliases.clonesWithSources(storeId).forEach((clone, source) -> {
                sourceOrCloneIds.put(clone, source);
                sourceOrCloneIds.put(source, clone);
            });
        }
        return sourceOrCloneIds;
    }

    private PriceImportLine evaluate(PriceFileRow row, Product product) {
        PriceValues previous = PriceValues.of(product);
        PriceImportLine unchanged = new PriceImportLine(row, product.getProductId(), product.getName(), previous, null, null);
        Integer min = price(row.minGrossPrice(), previous.minGrossPrice());
        Integer max = price(row.maxGrossPrice(), previous.maxGrossPrice());
        if (min == null || max == null) {
            return unchanged.rejected(PriceImportRejection.INVALID_PRICE);
        }
        List<String> typedSuppliers = names(row.maxGrossSuppliers());
        boolean sameSuppliers = typedSuppliers.isEmpty()
                || lowerCase(typedSuppliers).equals(lowerCase(names(previous.maxGrossSuppliers())))
                || lowerCase(identities(typedSuppliers)).equals(lowerCase(names(previous.maxGrossSuppliers())));
        PriceValues next = new PriceValues(min, max,
                sameSuppliers ? previous.maxGrossSuppliers() : String.join(", ", identities(typedSuppliers)));
        // Before the rules: a downloaded file sent back as it is must not complain about what the product already holds.
        if (next.equals(previous)) {
            return unchanged;
        }
        if (!sameSuppliers && !supplierIdentities.keySet().containsAll(lowerCase(typedSuppliers))) {
            return unchanged.rejected(PriceImportRejection.UNKNOWN_SUPPLIER);
        }
        if (max > 0 && min > max) {
            return unchanged.rejected(PriceImportRejection.MIN_ABOVE_MAX);
        }
        if (min == 0 && product.hasAvailabilityType(ProductAvailabilityType.AlwaysAvailable)) {
            return unchanged.rejected(PriceImportRejection.PRICE_REQUIRED);
        }
        return new PriceImportLine(row, product.getProductId(), product.getName(), previous, next, null);
    }

    /** Pricing compares offers with the identity, so a name from the panel is never stored as it is. */
    private List<String> identities(List<String> names) {
        return names.stream().map(name -> supplierIdentities.getOrDefault(lowerCase(name), name)).toList();
    }

    /** The typed price, the current one for an empty cell, null for anything that is not a price. */
    private static Integer price(String typed, int current) {
        String digits = typed.replaceAll("[\\s\\u00a0\\u202f]", "");
        if (digits.isEmpty()) {
            return current;
        }
        Matcher matcher = PRICE.matcher(digits);
        return matcher.matches() ? Integer.valueOf(matcher.group(1)) : null;
    }

    private static List<String> names(String suppliers) {
        return Arrays.stream(suppliers.split(",")).map(String::trim).filter(name -> !name.isEmpty()).toList();
    }

    private static List<String> lowerCase(List<String> names) {
        return names.stream().map(PriceImportEvaluation::lowerCase).toList();
    }

    private static String lowerCase(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
