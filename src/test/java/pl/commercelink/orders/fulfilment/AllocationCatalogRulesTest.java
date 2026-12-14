package pl.commercelink.orders.fulfilment;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.pim.api.PimCatalog;
import pl.commercelink.pim.api.PimEntry;
import pl.commercelink.pim.api.PimView;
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

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AllocationCatalogRulesTest {

    private static final String STORE_ID = "store-1";
    private static final String EAN = "5900000000014";
    private static final String OTHER_EAN = "5900000000021";

    @Mock
    private ProductCatalogRepository productCatalogRepository;
    @Mock
    private ProductRepository productRepository;
    @Mock
    private PimCatalog pimCatalog;
    @Mock
    private PimView pimView;
    @Mock
    private StorePimAliases storePimAliases;
    @InjectMocks
    private AllocationCatalogRules rules;

    private final Store store = new Store();
    private final ProductCatalog catalog = new ProductCatalog(STORE_ID, "Catalog");

    @BeforeEach
    void setUp() {
        store.setStoreId(STORE_ID);
        store.setFulfilmentConfiguration(new FulfilmentConfiguration());
        when(pimCatalog.withStoreData(STORE_ID)).thenReturn(pimView);
        when(pimView.findByGtin(org.mockito.ArgumentMatchers.anyString())).thenReturn(Optional.empty());
        when(productCatalogRepository.findAll(STORE_ID)).thenReturn(List.of(catalog));
    }

    @Test
    void itemTakesTheMinProfitOfItsProductsPricingGroup() {
        // given
        category("cat-1", CategoryDefinitionType.Managed, definition("Default", 20), definition("Premium", 80));
        product(EAN, "pim-1", "cat-1", "p-1", "Premium");

        // when
        OptionalInt minProfit = rules.forStore(store).minProfitOf(item(EAN));

        // then
        assertThat(minProfit).hasValue(80);
    }

    @Test
    void lowestMinProfitWinsWhenTheProductSitsInSeveralCategories() {
        // given
        category("cat-1", CategoryDefinitionType.Managed, definition("Default", 50));
        category("cat-2", CategoryDefinitionType.Managed, definition("Default", 30));
        when(pimView.findByGtin(EAN)).thenReturn(Optional.of(entry("pim-1")));
        when(storePimAliases.aliasesOf(STORE_ID, "pim-1")).thenReturn(Set.of("pim-1"));
        Product first = stored("pim-1", "cat-1", "p-1", "Default");
        Product second = stored("pim-1", "cat-2", "p-2", "Default");
        when(productRepository.findAllByPimId("pim-1")).thenReturn(List.of(first, second));

        // when
        OptionalInt minProfit = rules.forStore(store).minProfitOf(item(EAN));

        // then
        assertThat(minProfit).hasValue(30);
    }

    @Test
    void lowestMinProfitWinsAmongTheCodesOfOneItem() {
        // given
        category("cat-1", CategoryDefinitionType.Managed, definition("Default", 50), definition("Cheap", 10));
        product(EAN, "pim-1", "cat-1", "p-1", "Default");
        product(OTHER_EAN, "pim-2", "cat-1", "p-2", "Cheap");

        // when
        OptionalInt minProfit = rules.forStore(store).minProfitOf(item(EAN + ":" + OTHER_EAN));

        // then
        assertThat(minProfit).hasValue(10);
    }

    @Test
    void productPinnedToTheStoresCloneIsFoundByItsSource() {
        // given
        category("cat-1", CategoryDefinitionType.Managed, definition("Default", 40));
        when(pimView.findByGtin(EAN)).thenReturn(Optional.of(entry("pim-source")));
        when(storePimAliases.aliasesOf(STORE_ID, "pim-source")).thenReturn(Set.of("pim-source", "pim-clone"));
        when(productRepository.findAllByPimId("pim-source")).thenReturn(List.of());
        Product onClone = stored("pim-clone", "cat-1", "p-1", "Default");
        when(productRepository.findAllByPimId("pim-clone")).thenReturn(List.of(onClone));

        // when
        OptionalInt minProfit = rules.forStore(store).minProfitOf(item(EAN));

        // then
        assertThat(minProfit).hasValue(40);
    }

    @Test
    void productOfAnotherStoresCategoryIsIgnored() {
        // given
        category("cat-1", CategoryDefinitionType.Managed, definition("Default", 40));
        product(EAN, "pim-1", "cat-of-another-store", "p-1", "Default");

        // when
        OptionalInt minProfit = rules.forStore(store).minProfitOf(item(EAN));

        // then
        assertThat(minProfit).isEmpty();
    }

    @Test
    void rowsOfAnAutomaticCategoryGiveNoThreshold() {
        // given
        category("cat-1", CategoryDefinitionType.Dynamic, definition("Default", 40));
        product(EAN, "pim-1", "cat-1", "p-1", "Default");

        // when
        OptionalInt minProfit = rules.forStore(store).minProfitOf(item(EAN));

        // then
        assertThat(minProfit).isEmpty();
    }

    @Test
    void itemWithoutACatalogProductHasNoThreshold() {
        // when
        OptionalInt minProfit = rules.forStore(store).minProfitOf(item(EAN));

        // then
        assertThat(minProfit).isEmpty();
    }

    @Test
    void productWhosePricingGroupTheCategoryDoesNotHoldGivesNoThreshold() {
        // given
        category("cat-1", CategoryDefinitionType.Managed, definition("Default", 20));
        product(EAN, "pim-1", "cat-1", "p-1", "Premium");

        // when
        OptionalInt minProfit = rules.forStore(store).minProfitOf(item(EAN));

        // then
        assertThat(minProfit).isEmpty();
    }

    @Test
    void productWithoutAPricingGroupGivesNoThreshold() {
        // given
        category("cat-1", CategoryDefinitionType.Managed, definition("Default", 20));
        product(EAN, "pim-1", "cat-1", "p-1", null);

        // when
        OptionalInt minProfit = rules.forStore(store).minProfitOf(item(EAN));

        // then
        assertThat(minProfit).isEmpty();
    }

    @Test
    void pricingGroupNamedTwiceInTheCategoryGivesNoThreshold() {
        // given
        category("cat-1", CategoryDefinitionType.Managed, definition("Premium", 20), definition("premium", 20));
        product(EAN, "pim-1", "cat-1", "p-1", "Premium");

        // when
        OptionalInt minProfit = rules.forStore(store).minProfitOf(item(EAN));

        // then
        assertThat(minProfit).isEmpty();
    }

    @Test
    void thresholdThatWasFoundCountsWhenAnotherProductOfTheItemHasNoPricingGroup() {
        // given
        category("cat-1", CategoryDefinitionType.Managed, definition("Default", 50));
        category("cat-2", CategoryDefinitionType.Managed, definition("Default", 30));
        when(pimView.findByGtin(EAN)).thenReturn(Optional.of(entry("pim-1")));
        when(storePimAliases.aliasesOf(STORE_ID, "pim-1")).thenReturn(Set.of("pim-1"));
        Product priced = stored("pim-1", "cat-1", "p-1", "Default");
        Product withoutGroup = stored("pim-1", "cat-2", "p-2", "Gone");
        when(productRepository.findAllByPimId("pim-1")).thenReturn(List.of(priced, withoutGroup));

        // when
        OptionalInt minProfit = rules.forStore(store).minProfitOf(item(EAN));

        // then
        assertThat(minProfit).hasValue(50);
    }

    @Test
    void categoryWithoutTheAllocationFlagGivesNoThreshold() {
        // given
        category("cat-1", CategoryDefinitionType.Managed, definition("Default", 20))
                .setIncludedInAutomatedSupplierAllocation(false);
        product(EAN, "pim-1", "cat-1", "p-1", "Default");

        // when
        OptionalInt minProfit = rules.forStore(store).minProfitOf(item(EAN));

        // then
        assertThat(minProfit).isEmpty();
    }

    @Test
    void onlyTheCategoriesWithTheAllocationFlagCountWhenTheProductSitsInSeveral() {
        // given: the category without the flag would give the lower threshold
        category("cat-1", CategoryDefinitionType.Managed, definition("Default", 30));
        category("cat-2", CategoryDefinitionType.Managed, definition("Default", 5))
                .setIncludedInAutomatedSupplierAllocation(false);
        when(pimView.findByGtin(EAN)).thenReturn(Optional.of(entry("pim-1")));
        when(storePimAliases.aliasesOf(STORE_ID, "pim-1")).thenReturn(Set.of("pim-1"));
        Product allocating = stored("pim-1", "cat-1", "p-1", "Default");
        Product other = stored("pim-1", "cat-2", "p-2", "Default");
        when(productRepository.findAllByPimId("pim-1")).thenReturn(List.of(allocating, other));

        // when
        OptionalInt minProfit = rules.forStore(store).minProfitOf(item(EAN));

        // then
        assertThat(minProfit).hasValue(30);
    }

    @Test
    void storeHasAllocatingCategoriesOnlyWithAManualCategoryThatHasTheFlag() {
        // given
        category("cat-1", CategoryDefinitionType.Dynamic, definition("Default", 20));
        category("cat-2", CategoryDefinitionType.Managed, definition("Default", 20))
                .setIncludedInAutomatedSupplierAllocation(false);

        // when
        boolean withoutFlag = rules.forStore(store).hasAllocatingCategories();
        category("cat-3", CategoryDefinitionType.Managed, definition("Default", 20));
        boolean withFlag = rules.forStore(store).hasAllocatingCategories();

        // then
        assertThat(withoutFlag).isFalse();
        assertThat(withFlag).isTrue();
    }

    private CategoryDefinition category(String categoryId, CategoryDefinitionType type, PriceDefinition... definitions) {
        CategoryDefinition category = new CategoryDefinition().withName(categoryId);
        category.setCategoryId(categoryId);
        category.setType(type);
        category.setIncludedInAutomatedSupplierAllocation(true);
        for (PriceDefinition definition : definitions) {
            category.withPriceDefinition(definition);
        }
        catalog.getCategories().add(category);
        return category;
    }

    private void product(String ean, String pimId, String categoryId, String productId, String pricingGroup) {
        when(pimView.findByGtin(ean)).thenReturn(Optional.of(entry(pimId)));
        when(storePimAliases.aliasesOf(STORE_ID, pimId)).thenReturn(Set.of(pimId));
        Product product = stored(pimId, categoryId, productId, pricingGroup);
        when(productRepository.findAllByPimId(pimId)).thenReturn(List.of(product));
    }

    private Product stored(String pimId, String categoryId, String productId, String pricingGroup) {
        Product product = new Product(categoryId, pimId, null, null, null, null, "Product", pricingGroup);
        product.setProductId(productId);
        when(productRepository.findByProductId(categoryId, productId)).thenReturn(product);
        return product;
    }

    private static PriceDefinition definition(String pricingGroup, int minProfit) {
        return new PriceDefinition(1.1, minProfit, 0, 0, 0, pricingGroup);
    }

    private static PimEntry entry(String pimId) {
        return new PimEntry(pimId, List.of(), "Brand", "Name", "Category", "Subcategory", true, null, null, null, null);
    }

    private static OrderItem item(String sku) {
        return new OrderItem("order-1", "Category", "Product", 1, 199.99, sku, false);
    }
}
