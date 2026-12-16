package pl.commercelink.orders.fulfilment;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
import pl.commercelink.stores.Store;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * What the store's catalog says about allocating an order item to a supplier automatically: the profit (gross PLN per
 * unit) an offer has to leave, or none, and then the item is never allocated automatically.
 * <p>
 * The profit is the minimal profit of the pricing group of the store's catalog product behind the item's codes, read
 * only from manual categories with "allocate at suppliers automatically" on (off by default); the lowest one when
 * several such products or codes answer, whatever the other categories of the same goods say. A product whose pricing
 * group its category does not hold exactly once gives none. There is no store-wide threshold, since no single amount
 * fits goods of different value.
 */
@Slf4j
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
        private final Map<String, OptionalInt> minProfitByCode = new HashMap<>();
        // only manual categories count: the rows of an automatic one only wait for its return to manual
        private final Map<String, CategoryDefinition> allocatingCategories = new HashMap<>();

        private ForStore(Store store) {
            this.store = store;
            for (ProductCatalog catalog : productCatalogRepository.findAll(store.getStoreId())) {
                for (CategoryDefinition category : catalog.getCategories()) {
                    if (category.hasType(CategoryDefinitionType.Managed) && category.isIncludedInAutomatedSupplierAllocation()) {
                        allocatingCategories.put(category.getCategoryId(), category);
                    }
                }
            }
        }

        boolean hasAllocatingCategories() {
            return !allocatingCategories.isEmpty();
        }

        OptionalInt minProfitOf(OrderItem item) {
            OptionalInt lowest = OptionalInt.empty();
            for (String code : codesOf(item)) {
                lowest = lowerOf(lowest, minProfitByCode.computeIfAbsent(code.trim(), this::readMinProfitOf));
            }
            return lowest;
        }

        // a SKU joined with ":" lists codes of the same goods
        private List<String> codesOf(OrderItem item) {
            return item.hasSKU() ? List.of(item.getSku().split(":")) : List.of();
        }

        private OptionalInt readMinProfitOf(String code) {
            OptionalInt lowest = OptionalInt.empty();
            for (Product product : catalogProductsOf(code)) {
                lowest = lowerOf(lowest, minProfitOfProduct(product));
            }
            return lowest;
        }

        // PimIdIndex spans every store; a product pinned to the store's clone and one still on its source are the
        // same product
        private List<Product> catalogProductsOf(String code) {
            String ean = OfferEans.unify(code);
            if (allocatingCategories.isEmpty() || StringUtils.isBlank(ean)) {
                return List.of();
            }
            Optional<String> pimId = pimCatalog.withStoreData(store.getStoreId()).findByGtin(ean).map(PimEntry::pimId);
            if (pimId.isEmpty()) {
                log.warn("No minimal profit for code {} in store {}: the PIM has no single entry for this EAN",
                        code, store.getStoreId());
                return List.of();
            }
            List<Product> products = storePimAliases.aliasesOf(store.getStoreId(), pimId.get()).stream()
                    .flatMap(alias -> productRepository.findAllByPimId(alias).stream())
                    .filter(product -> allocatingCategories.containsKey(product.getCategoryId()))
                    .toList();
            if (products.isEmpty()) {
                log.warn("No minimal profit for code {} in store {}: no product of PIM entry {} in a category with "
                        + "automated supplier allocation on", code, store.getStoreId(), pimId.get());
            }
            return products;
        }

        // the index carries keys only, so the product is read in full to learn its pricing group
        private OptionalInt minProfitOfProduct(Product indexed) {
            Product product = productRepository.findByProductId(indexed.getCategoryId(), indexed.getProductId());
            if (product == null) {
                return OptionalInt.empty();
            }
            CategoryDefinition category = allocatingCategories.get(indexed.getCategoryId());
            List<PriceDefinition> ofGroup = category.priceDefinitionsOf(product.getPricingGroup());
            if (ofGroup.size() != 1) {
                // none: nothing says what the product has to earn; several: nothing says which of them does
                log.warn("Order item not allocated by the minimal profit of product {} in category {} of store {}: "
                                + "its pricing group '{}' is defined {} times there",
                        product.getProductId(), category.getCategoryId(), store.getStoreId(),
                        product.getPricingGroup(), ofGroup.size());
                return OptionalInt.empty();
            }
            return OptionalInt.of(ofGroup.get(0).getMinProfit());
        }
    }

    private static OptionalInt lowerOf(OptionalInt current, OptionalInt other) {
        if (current.isEmpty()) {
            return other;
        }
        return other.isPresent() && other.getAsInt() < current.getAsInt() ? other : current;
    }
}
