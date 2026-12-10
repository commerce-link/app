package pl.commercelink.orders.fulfilment;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import pl.commercelink.externaloffers.OfferEans;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.pim.api.PimCatalog;
import pl.commercelink.pim.api.PimEntry;
import pl.commercelink.products.CategoryDefinition;
import pl.commercelink.products.CategoryDefinitionType;
import pl.commercelink.products.PriceDefinition;
import pl.commercelink.products.Product;
import pl.commercelink.products.ProductCatalog;
import pl.commercelink.products.ProductCatalogRepository;
import pl.commercelink.products.ProductRepository;
import pl.commercelink.products.information.StorePimAliases;
import pl.commercelink.stores.FulfilmentConfiguration;
import pl.commercelink.stores.Store;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * What the store's catalog says about allocating an order item to a supplier automatically.
 * <p>
 * Whether it may be at all: not when a category with "do not allocate at suppliers automatically" stands behind one
 * of the item's codes, either through a product of that (manual) category or through the PIM category of the code's
 * PIM entry being mapped to it; one such category is enough, whatever the others say.
 * <p>
 * And the profit (gross PLN per unit) it has to leave: the minimal profit of the pricing group of the store's catalog
 * product behind the item's codes, the lowest one when several products or codes answer. An item no product of a
 * manual category stands behind takes the store's fallback
 * ({@link FulfilmentConfiguration#getAutomatedAllocationFallbackMinProfit()}); without one it has no threshold and is
 * never allocated automatically.
 */
@Component
@RequiredArgsConstructor
class AllocationCatalogRules {

    private final ProductCatalogRepository productCatalogRepository;
    private final ProductRepository productRepository;
    private final PimCatalog pimCatalog;
    private final StorePimAliases storePimAliases;

    ForStore forStore(Store store) {
        return new ForStore(store);
    }

    final class ForStore {

        private final Store store;
        private final Map<String, CodeRules> rulesByCode = new HashMap<>();
        private Map<String, CategoryDefinition> managedCategories;
        private Set<String> excludedPimCategoryIds;

        private ForStore(Store store) {
            this.store = store;
        }

        boolean excludes(OrderItem item) {
            return codesOf(item).stream().anyMatch(code -> rulesOf(code).excluded());
        }

        OptionalInt minProfitOf(OrderItem item) {
            OptionalInt lowest = OptionalInt.empty();
            for (String code : codesOf(item)) {
                lowest = lowerOf(lowest, rulesOf(code).minProfit());
            }
            return lowest.isPresent() ? lowest : fallbackMinProfit();
        }

        // a SKU joined with ":" lists codes of the same goods
        private List<String> codesOf(OrderItem item) {
            return item.hasSKU() ? List.of(item.getSku().split(":")) : List.of();
        }

        private OptionalInt fallbackMinProfit() {
            FulfilmentConfiguration configuration = store.getFulfilmentConfiguration();
            Integer fallback = configuration == null ? null : configuration.getAutomatedAllocationFallbackMinProfit();
            return fallback == null ? OptionalInt.empty() : OptionalInt.of(fallback);
        }

        private CodeRules rulesOf(String code) {
            return rulesByCode.computeIfAbsent(code.trim(), this::readRulesOf);
        }

        private CodeRules readRulesOf(String code) {
            String ean = OfferEans.unify(code);
            Optional<PimEntry> entry = StringUtils.isBlank(ean)
                    ? Optional.empty()
                    : pimCatalog.withStoreData(store.getStoreId()).findByGtin(ean);
            if (entry.isEmpty()) {
                return CodeRules.NONE;
            }
            // PimIdIndex spans every store; a product pinned to the store's clone and one still on its source are
            // the same product
            List<Product> indexedProducts = storePimAliases.aliasesOf(store.getStoreId(), entry.get().pimId()).stream()
                    .flatMap(pimId -> productRepository.findAllByPimId(pimId).stream())
                    .filter(product -> managedCategories().containsKey(product.getCategoryId()))
                    .toList();
            boolean excluded = excludedPimCategoryIds().contains(entry.get().categoryId())
                    || indexedProducts.stream()
                    .map(product -> managedCategories().get(product.getCategoryId()))
                    .anyMatch(CategoryDefinition::isExcludedFromAutomatedSupplierAllocation);
            if (excluded) {
                return CodeRules.EXCLUDED;
            }
            OptionalInt lowest = OptionalInt.empty();
            for (Product indexed : indexedProducts) {
                lowest = lowerOf(lowest, minProfitOfProduct(indexed));
            }
            return new CodeRules(false, lowest);
        }

        // the index carries keys only, so the product is read in full to learn its pricing group
        private OptionalInt minProfitOfProduct(Product indexed) {
            CategoryDefinition category = managedCategories().get(indexed.getCategoryId());
            if (category.getPriceDefinitions() == null) {
                return OptionalInt.empty();
            }
            Product product = productRepository.findByProductId(indexed.getCategoryId(), indexed.getProductId());
            if (product == null || product.getPricingGroup() == null) {
                return OptionalInt.empty();
            }
            return category.getPriceDefinitions().stream()
                    .filter(definition -> definition.getPricingGroup() != null)
                    .filter(definition -> definition.hasPricingGroup(product.getPricingGroup()))
                    .mapToInt(PriceDefinition::getMinProfit)
                    .findFirst();
        }

        // the rows of an automatic category only wait for its return to manual and price nothing
        private Map<String, CategoryDefinition> managedCategories() {
            readCatalogs();
            return managedCategories;
        }

        // a flagged category of either type leaves out the goods of the PIM categories mapped to it: an automatic
        // one has no products of its own to go by
        private Set<String> excludedPimCategoryIds() {
            readCatalogs();
            return excludedPimCategoryIds;
        }

        private void readCatalogs() {
            if (managedCategories != null) {
                return;
            }
            managedCategories = new HashMap<>();
            excludedPimCategoryIds = new HashSet<>();
            for (ProductCatalog catalog : productCatalogRepository.findAll(store.getStoreId())) {
                for (CategoryDefinition category : catalog.getCategories()) {
                    if (category.hasType(CategoryDefinitionType.Managed)) {
                        managedCategories.put(category.getCategoryId(), category);
                    }
                    if (category.isExcludedFromAutomatedSupplierAllocation() && category.getPimCategoryIds() != null) {
                        excludedPimCategoryIds.addAll(category.getPimCategoryIds());
                    }
                }
            }
        }
    }

    /** What the catalog says about one code; a code without a PIM entry is neither excluded nor priced. */
    private record CodeRules(boolean excluded, OptionalInt minProfit) {

        private static final CodeRules NONE = new CodeRules(false, OptionalInt.empty());
        private static final CodeRules EXCLUDED = new CodeRules(true, OptionalInt.empty());
    }

    private static OptionalInt lowerOf(OptionalInt current, OptionalInt other) {
        if (current.isEmpty()) {
            return other;
        }
        return other.isPresent() && other.getAsInt() < current.getAsInt() ? other : current;
    }
}
