package pl.commercelink.products;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import pl.commercelink.inventory.InventoryKey;
import pl.commercelink.pim.ScopedPimCatalog;
import pl.commercelink.pim.api.PimCatalog;
import pl.commercelink.pim.api.PimEntry;
import pl.commercelink.taxonomy.Taxonomy;
import pl.commercelink.taxonomy.TaxonomyCache;
import pl.commercelink.taxonomy.TaxonomyRepository;

import java.lang.reflect.Constructor;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static pl.commercelink.pim.ScopedPimCatalog.globalEntry;
import static pl.commercelink.pim.ScopedPimCatalog.storeEntry;

class ProductDataResolverTest {

    private static final String STORE_ID = "s1";
    private static final String EAN = "5900000000590";
    private static final String OTHER_EAN = "5900000000606";

    private final TaxonomyCache taxonomy = new TaxonomyCache(mock(TaxonomyRepository.class));

    private ProductDataResolver resolver(PimEntry... entries) {
        return new ProductDataResolver(ScopedPimCatalog.of(entries), taxonomy);
    }

    private ProductDataResolver skippingResolver(PimEntry... entries) {
        return new ProductDataResolver(ScopedPimCatalog.of(entries), taxonomy, true);
    }

    @Test
    void storeEntryComesBeforeTheGlobalEntryAndTheTaxonomy() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = resolver(globalEntry("g1", EAN, "M-1", "GPU"),
                storeEntry("s1-1", STORE_ID, EAN, "M-1", "GPU"));

        // when
        Optional<ProductData> product = resolver.ofEan(STORE_ID, EAN);

        // then
        assertThat(product).map(ProductData::name).contains("Store s1-1");
    }

    @Test
    void globalEntryComesBeforeTheTaxonomy() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = resolver(globalEntry("g1", EAN, "M-1", "GPU"));

        // when
        Optional<ProductData> product = resolver.ofEan(STORE_ID, EAN);

        // then
        assertThat(product).contains(new ProductData("Global g1", "Brand", "Dyski SSD", "pim-ssd", EAN, "M-1", 1000, 1200));
    }

    @Test
    void emptyFieldsOfThePimEntryAreFilledFromTheTaxonomy() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = resolver(entryWithNameOnly("g1", EAN));

        // when
        Optional<ProductData> product = resolver.ofEan(STORE_ID, EAN);

        // then
        assertThat(product).contains(new ProductData("Global g1", "Samsung", "Dyski SSD", "pim-ssd", EAN, "M-1", 9, 60));
    }

    @Test
    void categoryOfThePimEntryComesWithItsId() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = resolver(entryWithCategory("g1", EAN, "Karty graficzne", "pim-gpu"));

        // when
        Optional<ProductData> product = resolver.ofEan(STORE_ID, EAN);

        // then
        assertThat(product).map(ProductData::category).contains("Karty graficzne");
        assertThat(product).map(ProductData::categoryId).contains("pim-gpu");
    }

    @Test
    void categoryOfThePimEntryWithoutAnIdGivesWayToTheTaxonomyCategoryWithItsId() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = resolver(entryWithCategory("g1", EAN, "Karty graficzne", null));

        // when
        Optional<ProductData> product = resolver.ofEan(STORE_ID, EAN);

        // then
        assertThat(product).map(ProductData::category).contains("Dyski SSD");
        assertThat(product).map(ProductData::categoryId).contains("pim-ssd");
    }

    @Test
    void categoryOfThePimEntryWithoutAnIdStaysWhenTheTaxonomyHasNoIdEither() {
        // given
        taxonomy.add(new Taxonomy(EAN, "M-1", "Samsung", "Taxonomy name", "Dyski SSD", 1, 9, 60, null, null));
        ProductDataResolver resolver = resolver(entryWithCategory("g1", EAN, "Karty graficzne", null));

        // when
        Optional<ProductData> product = resolver.ofEan(STORE_ID, EAN);

        // then
        assertThat(product).map(ProductData::category).contains("Karty graficzne");
        assertThat(product).map(ProductData::categoryId).isEmpty();
    }

    @Test
    void pimEntryWithoutACategoryTakesBothTheCategoryAndItsIdFromTheTaxonomy() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = resolver(entryWithCategory("g1", EAN, " ", "pim-gpu"));

        // when
        Optional<ProductData> product = resolver.ofEan(STORE_ID, EAN);

        // then
        assertThat(product).map(ProductData::category).contains("Dyski SSD");
        assertThat(product).map(ProductData::categoryId).contains("pim-ssd");
    }

    @Test
    void emptyFieldsOfTheGroupsPimEntryAreFilledFromTheTaxonomy() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = resolver(entryWithNameOnly("g1", EAN));

        // when
        Optional<ProductData> product = resolver.ofGroup(STORE_ID, InventoryKey.fromPimIdAndEan("g1", EAN));

        // then
        assertThat(product).contains(new ProductData("Global g1", "Samsung", "Dyski SSD", "pim-ssd", EAN, "M-1", 9, 60));
    }

    @Test
    void emptyFieldsOfAnEntryFoundByPimIdAreFilledFromTheTaxonomyOfItsEan() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = resolver(entryWithNameOnly("g1", EAN));

        // when
        Optional<ProductData> product = resolver.ofPimId(STORE_ID, "g1");

        // then
        assertThat(product).contains(new ProductData("Global g1", "Samsung", "Dyski SSD", "pim-ssd", EAN, "M-1", 9, 60));
    }

    @Test
    void taxonomyAnswersWhenPimDoesNotKnowTheEan() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = resolver(globalEntry("g1", OTHER_EAN, "M-2", "GPU"));

        // when
        Optional<ProductData> product = resolver.ofEan(STORE_ID, EAN);

        // then
        assertThat(product).contains(new ProductData("Taxonomy name", "Samsung", "Dyski SSD", "pim-ssd", EAN, "M-1", 9, 60));
    }

    @Test
    void eanNobodyKnowsHasNoData() {
        // given
        ProductDataResolver resolver = resolver(globalEntry("g1", OTHER_EAN, "M-2", "GPU"));

        // when
        Optional<ProductData> product = resolver.ofEan(STORE_ID, EAN);

        // then
        assertThat(product).isEmpty();
    }

    @Test
    void withoutStoreTheStoreEntryIsNotSeen() {
        // given
        ProductDataResolver resolver = resolver(globalEntry("g1", EAN, "M-1", "GPU"),
                storeEntry("s1-1", STORE_ID, EAN, "M-1", "GPU"));

        // when
        Optional<ProductData> product = resolver.ofEan(null, EAN);

        // then
        assertThat(product).map(ProductData::name).contains("Global g1");
    }

    @Test
    void groupIsFoundInPimByItsPimIdBeforeTheTaxonomy() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = resolver(globalEntry("g1", OTHER_EAN, "M-2", "GPU"));

        // when
        Optional<ProductData> product = resolver.ofGroup(STORE_ID, InventoryKey.fromPimIdAndEan("g1", EAN));

        // then
        assertThat(product).map(ProductData::name).contains("Global g1");
    }

    @Test
    void taxonomyAnswersForAGroupPimDoesNotKnow() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = resolver(globalEntry("g1", OTHER_EAN, "M-2", "GPU"));

        // when
        Optional<ProductData> product = resolver.ofGroup(STORE_ID, InventoryKey.fromEan(EAN));

        // then
        assertThat(product).map(ProductData::name).contains("Taxonomy name");
    }

    @Test
    void groupNobodyKnowsHasNoData() {
        // given
        ProductDataResolver resolver = resolver(globalEntry("g1", OTHER_EAN, "M-2", "GPU"));

        // when
        Optional<ProductData> product = resolver.ofGroup(STORE_ID, InventoryKey.fromEan(EAN));

        // then
        assertThat(product).isEmpty();
    }

    @Test
    void storeEntryIsFoundByItsPimIdInItsStoreOnly() {
        // given
        ProductDataResolver resolver = resolver(storeEntry("s1-1", STORE_ID, EAN, "M-1", "GPU"));

        // when
        Optional<ProductData> inOwner = resolver.ofPimId(STORE_ID, "s1-1");
        Optional<ProductData> inOther = resolver.ofPimId("s2", "s1-1");

        // then
        assertThat(inOwner).map(ProductData::name).contains("Store s1-1");
        assertThat(inOther).isEmpty();
    }

    @Test
    void eanAndCodeAreUnified() {
        // given
        ProductDataResolver resolver = resolver(globalEntry("g1", "0" + EAN, " gv-n406 twf2 ", "GPU"));

        // when
        Optional<ProductData> product = resolver.ofPimId(STORE_ID, "g1");

        // then
        assertThat(product).map(ProductData::ean).contains(EAN);
        assertThat(product).map(ProductData::mfn).contains("GV-N406TWF2");
    }

    @Test
    void aBlankCodeIsNoCode() {
        // given
        ProductDataResolver resolver = resolver(globalEntry("g1", EAN, " ", "GPU"));

        // when
        Optional<ProductData> product = resolver.ofPimId(STORE_ID, "g1");

        // then
        assertThat(product).map(ProductData::mfn).isEmpty();
    }

    @Test
    void groupsAreAnsweredInTheirOrderLikeEachGroupAlone() {
        // given
        taxonomy.add(record(EAN));
        taxonomy.add(record(OTHER_EAN));
        ProductDataResolver resolver = resolver(globalEntry("g1", EAN, "M-1", "GPU"),
                storeEntry("s1-1", STORE_ID, EAN, "M-1", "GPU"));
        InventoryKey inPim = InventoryKey.fromPimIdAndEan("g1", EAN);
        InventoryKey inTaxonomy = InventoryKey.fromEan(OTHER_EAN);
        InventoryKey nowhere = InventoryKey.fromEan("5900000000613");

        // when
        List<ResolvedProduct> products = resolver.ofGroups(STORE_ID, List.of(nowhere, inTaxonomy, inPim));

        // then
        assertThat(products).extracting(ResolvedProduct::data).containsExactly(
                ProductData.UNKNOWN,
                resolver.ofGroup(STORE_ID, inTaxonomy).orElseThrow(),
                resolver.ofGroup(STORE_ID, inPim).orElseThrow());
        assertThat(products.get(2).data().name()).isEqualTo("Store s1-1");
    }

    @Test
    void groupsOfTheGlobalScopeDoNotSeeStoreEntries() {
        // given
        ProductDataResolver resolver = resolver(globalEntry("g1", EAN, "M-1", "GPU"),
                storeEntry("s1-1", STORE_ID, EAN, "M-1", "GPU"));

        // when
        List<ResolvedProduct> products = resolver.ofGroups(null, List.of(InventoryKey.fromEan(EAN)));

        // then
        assertThat(products).extracting(product -> product.data().name()).containsExactly("Global g1");
    }

    @Test
    void groupComesWithTheTaxonomyRecordReadForIt() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = resolver(globalEntry("g1", EAN, "M-1", "GPU"));

        // when
        List<ResolvedProduct> products = resolver.ofGroups(STORE_ID,
                List.of(InventoryKey.fromEan(EAN), InventoryKey.fromEan(OTHER_EAN)));

        // then
        assertThat(products).extracting(ResolvedProduct::taxonomy).containsExactly(record(EAN), Taxonomy.EMPTY);
    }

    @Test
    void allGroupsAreReadFromTheTaxonomyInOneCall() {
        // given
        TaxonomyCache counted = mock(TaxonomyCache.class);
        List<InventoryKey> groups = List.of(InventoryKey.fromEan(EAN), InventoryKey.fromEan(OTHER_EAN));
        when(counted.findAll(groups)).thenReturn(List.of(record(EAN), Taxonomy.EMPTY));
        ProductDataResolver resolver = new ProductDataResolver(ScopedPimCatalog.of(), counted);

        // when
        List<ResolvedProduct> products = resolver.ofGroups(STORE_ID, groups);

        // then
        assertThat(products).extracting(product -> product.data().name()).containsExactly("Taxonomy name", "N/A");
        verify(counted).findAll(groups);
        verifyNoMoreInteractions(counted);
    }

    @Test
    void unapprovedGlobalEntryIsSkippedAndTheTaxonomyAnswersWhenSkippingIsSwitchedOn() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = skippingResolver(unapproved(globalEntry("g1", EAN, "M-1", "GPU")));
        InventoryKey group = InventoryKey.fromPimIdAndEan("g1", EAN);

        // when
        Optional<ProductData> byEan = resolver.ofEan(STORE_ID, EAN);
        Optional<ProductData> byGroup = resolver.ofGroup(STORE_ID, group);
        List<ResolvedProduct> byGroups = resolver.ofGroups(STORE_ID, List.of(group));
        Optional<ProductData> byPimId = resolver.ofPimId(STORE_ID, "g1");

        // then
        ProductData fromTaxonomy = new ProductData("Taxonomy name", "Samsung", "Dyski SSD", "pim-ssd", EAN, "M-1", 9, 60);
        assertThat(byEan).contains(fromTaxonomy);
        assertThat(byGroup).contains(fromTaxonomy);
        assertThat(byGroups).extracting(ResolvedProduct::data).containsExactly(fromTaxonomy);
        assertThat(byPimId).contains(fromTaxonomy);
    }

    @Test
    void unapprovedGlobalEntryWithoutATaxonomyRecordGivesNothingWhenSkippingIsSwitchedOn() {
        // given
        ProductDataResolver resolver = skippingResolver(unapproved(globalEntry("g1", EAN, "M-1", "GPU")));

        // when
        Optional<ProductData> byEan = resolver.ofEan(STORE_ID, EAN);
        List<ResolvedProduct> byGroups = resolver.ofGroups(null, List.of(InventoryKey.fromEan(EAN)));
        Optional<ProductData> byPimId = resolver.ofPimId(null, "g1");

        // then
        assertThat(byEan).isEmpty();
        assertThat(byGroups).containsExactly(ResolvedProduct.UNKNOWN);
        assertThat(byPimId).isEmpty();
    }

    @Test
    void unapprovedGlobalEntryAnswersBeforeTheTaxonomyByDefault() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = resolver(unapproved(globalEntry("g1", EAN, "M-1", "GPU")));
        InventoryKey group = InventoryKey.fromPimIdAndEan("g1", EAN);

        // when
        Optional<ProductData> byEan = resolver.ofEan(STORE_ID, EAN);
        Optional<ProductData> byGroup = resolver.ofGroup(STORE_ID, group);
        List<ResolvedProduct> byGroups = resolver.ofGroups(STORE_ID, List.of(group));
        Optional<ProductData> byPimId = resolver.ofPimId(STORE_ID, "g1");

        // then
        ProductData fromPim = new ProductData("Global g1", "Brand", "Dyski SSD", "pim-ssd", EAN, "M-1", 1000, 1200);
        assertThat(byEan).contains(fromPim);
        assertThat(byGroup).contains(fromPim);
        assertThat(byGroups).extracting(ResolvedProduct::data).containsExactly(fromPim);
        assertThat(byPimId).contains(fromPim);
    }

    @Test
    void unapprovedGlobalEntryAnswersBeforeTheTaxonomyWhenSkippingIsSwitchedOff() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = new ProductDataResolver(
                ScopedPimCatalog.of(unapproved(globalEntry("g1", EAN, "M-1", "GPU"))), taxonomy, false);

        // when
        Optional<ProductData> product = resolver.ofEan(STORE_ID, EAN);

        // then
        assertThat(product).map(ProductData::name).contains("Global g1");
    }

    @Test
    void springTakesUnapprovedGlobalEntriesUnlessTheSwitchIsSet() throws NoSuchMethodException {
        // given
        Constructor<ProductDataResolver> autowired = ProductDataResolver.class.getConstructor(
                PimCatalog.class, TaxonomyCache.class, boolean.class);

        // when
        Value skipSwitch = autowired.getParameters()[2].getAnnotation(Value.class);

        // then
        assertThat(skipSwitch.value()).isEqualTo("${product-data.skip-unapproved-global-entries:false}");
    }

    @Test
    void approvedGlobalEntryAnswersWhetherSkippingIsOnOrOff() {
        // given
        taxonomy.add(record(EAN));
        PimEntry approved = globalEntry("g1", EAN, "M-1", "GPU");

        // when
        Optional<ProductData> skipping = new ProductDataResolver(ScopedPimCatalog.of(approved), taxonomy, true)
                .ofEan(STORE_ID, EAN);
        Optional<ProductData> notSkipping = new ProductDataResolver(ScopedPimCatalog.of(approved), taxonomy, false)
                .ofEan(STORE_ID, EAN);

        // then
        assertThat(skipping).map(ProductData::name).contains("Global g1");
        assertThat(notSkipping).isEqualTo(skipping);
    }

    @Test
    void storeEntryIsNeverSkippedForBeingUnapproved() {
        // given
        taxonomy.add(record(EAN));
        ProductDataResolver resolver = skippingResolver(globalEntry("g1", EAN, "M-1", "GPU"),
                unapproved(storeEntry("s1-1", STORE_ID, EAN, "M-1", "GPU")));

        // when
        Optional<ProductData> byEan = resolver.ofEan(STORE_ID, EAN);
        List<ResolvedProduct> byGroups = resolver.ofGroups(STORE_ID, List.of(InventoryKey.fromEan(EAN)));
        Optional<ProductData> byPimId = resolver.ofPimId(STORE_ID, "s1-1");

        // then
        assertThat(byEan).map(ProductData::name).contains("Store s1-1");
        assertThat(byGroups).extracting(product -> product.data().name()).containsExactly("Store s1-1");
        assertThat(byPimId).map(ProductData::name).contains("Store s1-1");
    }

    private static PimEntry unapproved(PimEntry entry) {
        return new PimEntry(entry.pimId(), entry.identifiers(), entry.brand(), entry.name(), entry.category(),
                entry.subcategory(), false, entry.netWeightInGrams(), entry.grossWeightInGrams(), entry.categoryId(),
                entry.ownerStoreId(), entry.clonedFromPimId(), entry.eanOnlyMatching());
    }

    private static PimEntry entryWithNameOnly(String pimId, String gtin) {
        return new PimEntry(pimId, ScopedPimCatalog.identifiers(gtin, null), " ", "Global " + pimId, null, null, true,
                null, null);
    }

    private static PimEntry entryWithCategory(String pimId, String gtin, String category, String categoryId) {
        return new PimEntry(pimId, ScopedPimCatalog.identifiers(gtin, null), "Brand", "Global " + pimId, category, null,
                true, null, null, categoryId);
    }

    private static Taxonomy record(String ean) {
        return new Taxonomy(ean, "M-1", "Samsung", "Taxonomy name", "Dyski SSD", 1, 9, 60, null, "pim-ssd");
    }
}
