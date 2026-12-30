package pl.commercelink.products.priceimport;

import com.amazonaws.services.dynamodbv2.model.ConditionalCheckFailedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pl.commercelink.products.CategoryDefinition;
import pl.commercelink.products.CategoryDefinitionType;
import pl.commercelink.products.Product;
import pl.commercelink.products.ProductAvailabilityType;
import pl.commercelink.products.ProductCatalog;
import pl.commercelink.products.ProductRepository;
import pl.commercelink.products.information.StorePimAliases;
import pl.commercelink.stores.ConnectionMode;
import pl.commercelink.stores.FulfilmentConfiguration;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoreSupplierConnection;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PriceImportServiceTest {

    @Mock
    private ProductRepository productRepository;
    @Mock
    private StorePimAliases aliases;
    @Mock
    private PriceImportHistory history;

    private PriceImportService service;
    private Store store;
    private ProductCatalog catalog;
    private Product product;

    @BeforeEach
    void setUp() {
        service = new PriceImportService(productRepository, aliases, history);
        store = new Store();
        store.setStoreId("store-1");
        StoreSupplierConnection manual = new StoreSupplierConnection("manual-k7f3a9c2", ConnectionMode.MANUAL);
        manual.setLabel("Hurtownia X");
        FulfilmentConfiguration configuration = new FulfilmentConfiguration();
        configuration.setSupplierConnections(new ArrayList<>(List.of(
                new StoreSupplierConnection("Acme", ConnectionMode.GLOBAL),
                new StoreSupplierConnection("Elko", ConnectionMode.GLOBAL), manual)));
        store.setFulfilmentConfiguration(configuration);

        catalog = new ProductCatalog("store-1", "Parts");
        catalog.getCategories().add(category("gpu", CategoryDefinitionType.Managed));
        catalog.getCategories().add(category("auto", CategoryDefinitionType.Dynamic));
        product = product("pim-1", 100, 150, "Acme");
        products(product);
    }

    @Test
    void changesOnlyTheMinimumWhenTheOtherCellsAreEmpty() {
        assertChanged(preview("120", "", ""), new PriceValues(120, 150, "Acme"));
    }

    @Test
    void zeroRemovesBothLimits() {
        assertChanged(preview("0", "0", ""), new PriceValues(0, 0, "Acme"));
    }

    @Test
    void acceptsAPriceWithZeroCentsOrAThousandsSpace() {
        assertChanged(preview("199,00", "1 299", ""), new PriceValues(199, 1299, "Acme"));
        assertChanged(preview("199.00", "1\u00a0299", ""), new PriceValues(199, 1299, "Acme"));
    }

    @Test
    void changesTheSuppliersOfTheMaximumPrice() {
        assertChanged(preview("", "", "Acme,Elko"), new PriceValues(100, 150, "Acme, Elko"));
        assertChanged(preview("", "", "warehouse"), new PriceValues(100, 150, "Warehouse"));
    }

    @Test
    void aSupplierGivenByItsNameInThePanelIsSavedUnderTheIdentityPricingComparesWith() {
        assertChanged(preview("", "", "hurtownia x, Elko"), new PriceValues(100, 150, "manual-k7f3a9c2, Elko"));
        assertChanged(preview("", "", "manual-k7f3a9c2"), new PriceValues(100, 150, "manual-k7f3a9c2"));
    }

    @Test
    void rejectsPricesThatAreNotWholeZlotys() {
        for (String price : List.of("199,99", "-5", "abc", "1.299", "99999999999")) {
            assertRejected(preview(price, "", ""), PriceImportRejection.INVALID_PRICE);
            assertRejected(preview("", price, ""), PriceImportRejection.INVALID_PRICE);
        }
    }

    @Test
    void rejectsAMinimumAboveTheMaximumTheProductAlreadyHas() {
        assertRejected(preview("160", "", ""), PriceImportRejection.MIN_ABOVE_MAX);
    }

    @Test
    void rejectsASupplierTheStoreDoesNotHave() {
        assertRejected(preview("", "", "Acme, Nieznany"), PriceImportRejection.UNKNOWN_SUPPLIER);
    }

    @Test
    void rejectsAZeroMinimumOfAnAlwaysAvailableProduct() {
        // given
        product.setAvailabilityType(ProductAvailabilityType.AlwaysAvailable);

        // when / then
        assertRejected(preview("0", "", ""), PriceImportRejection.PRICE_REQUIRED);
    }

    @Test
    void theValuesTheProductHasAreNoChange() {
        assertThat(preview("100", "150", "acme").status()).isEqualTo(PriceImportLine.Status.UNCHANGED);
        assertThat(preview("", "", "").status()).isEqualTo(PriceImportLine.Status.UNCHANGED);
    }

    @Test
    void theDownloadedFileUploadedAsItIsChangesAndRejectsNothing() {
        // given
        products(product("pim-1", 200, 150, "Dawny dostawca"), product("pim-2", 0, 0, null));

        // when
        List<PriceImportLine> lines = service.preview(store, catalog,
                PriceFile.parse(PriceFile.decode(service.currentPrices(catalog, true))));

        // then
        assertThat(lines).extracting(PriceImportLine::status)
                .containsExactly(PriceImportLine.Status.UNCHANGED, PriceImportLine.Status.UNCHANGED);
    }

    @Test
    void theDownloadedFileOfTwoProductsWithOnePimIdChangesAndRejectsNothing() {
        // given
        products(product("pim-1", 100, 150, "Acme"), product("pim-1", 10, 0, null));

        // when
        List<PriceImportLine> lines = service.preview(store, catalog,
                PriceFile.parse(PriceFile.decode(service.currentPrices(catalog, true))));

        // then
        assertThat(lines).extracting(PriceImportLine::status)
                .containsExactly(PriceImportLine.Status.UNCHANGED, PriceImportLine.Status.UNCHANGED);
    }

    @Test
    void aChangedAndARejectedRowNameTheirProduct() {
        // given
        Product product = product("pim-1", 100, 150, "Acme");
        products(product);

        // when / then
        assertThat(preview("120", "", "").productId()).isEqualTo(product.getProductId()).isNotBlank();
        assertThat(preview("abc", "", "").productId()).isEqualTo(product.getProductId());
    }

    @Test
    void rejectsRowsThatNameNoProductOfAManualCategoryOfTheCatalog() {
        assertRejected(preview(row(2, "foreign", "pim-1", "1", "", "")), PriceImportRejection.UNKNOWN_CATEGORY);
        assertRejected(preview(row(2, "auto", "pim-1", "1", "", "")), PriceImportRejection.AUTOMATIC_CATEGORY);
        assertRejected(preview(row(2, "gpu", "1,23E+11", "1", "", "")), PriceImportRejection.UNKNOWN_PRODUCT);
        assertRejected(preview(row(2, "gpu", "", "1", "", "")), PriceImportRejection.MISSING_ID);
        assertRejected(preview(row(2, "", "pim-1", "1", "", "")), PriceImportRejection.MISSING_ID);
        verify(productRepository, never()).findAll("foreign");
        verify(productRepository, never()).findAll("auto");
    }

    @Test
    void findsAProductPinnedToTheStoresCloneByTheSourceIdAndTheOtherWayRound() {
        // given
        when(aliases.clonesWithSources("store-1")).thenReturn(Map.of("clone-1", "source-1", "clone-2", "source-2"));
        products(product("clone-1", 100, 150, null), product("source-2", 100, 150, null));

        // when / then
        assertChanged(preview(row(2, "gpu", "source-1", "120", "", "")), new PriceValues(120, 150, ""));
        assertChanged(preview(row(2, "gpu", "clone-2", "120", "", "")), new PriceValues(120, 150, ""));
    }

    @Test
    void rejectsEveryRowOfAProductNamedMoreThanOnce() {
        // when
        List<PriceImportLine> lines = service.preview(store, catalog,
                List.of(row(2, "gpu", "pim-1", "110", "", ""), row(3, "gpu", "pim-1", "120", "", "")));

        // then
        assertThat(lines).extracting(PriceImportLine::rejection)
                .containsExactly(PriceImportRejection.REPEATED, PriceImportRejection.REPEATED);
    }

    @Test
    void changesEveryProductOfTheCategoryWithThePimId() {
        // given
        products(product, product("pim-1", 10, 0, null));

        // when
        List<PriceImportLine> lines = service.preview(store, catalog, List.of(row(2, "gpu", "pim-1", "120", "", "")));

        // then
        assertThat(lines).extracting(PriceImportLine::next)
                .containsExactly(new PriceValues(120, 150, "Acme"), new PriceValues(120, 0, ""));
    }

    @Test
    void thePreviewSavesNothing() {
        // when
        preview("120", "", "");

        // then
        assertThat(product.getSuggestedRetailPrice()).isEqualTo(100);
        verify(productRepository, never()).save(any());
        verify(history, never()).save(any(), any(), any());
    }

    @Test
    void confirmingSavesOnlyTheChangedProductAndRecordsTheChangedAndRejectedRows() {
        // given
        product.setPricingGroup("Premium");
        products(product, product("pim-2", 10, 20, null), product("pim-3", 10, 20, null));
        when(history.save(eq("store-1"), eq(catalog.getCatalogId()), any())).thenReturn("import-1");

        // when
        PriceImportService.Outcome outcome = service.confirm(store, catalog, "ceny.csv", List.of(
                row(2, "gpu", "pim-1", "120", "", ""), row(3, "gpu", "pim-2", "10", "", ""),
                row(4, "gpu", "pim-3", "abc", "", "")));

        // then
        ArgumentCaptor<Product> saved = ArgumentCaptor.forClass(Product.class);
        verify(productRepository).save(saved.capture());
        assertThat(saved.getValue()).isSameAs(product);
        assertThat(product.getSuggestedRetailPrice()).isEqualTo(120);
        assertThat(product.getMaxRetailPrice()).isEqualTo(150);
        assertThat(product.getMaxRetailPriceSuppliers()).isEqualTo("Acme");
        assertThat(product.getPricingGroup()).isEqualTo("Premium");
        assertThat(outcome.importId()).isEqualTo("import-1");
        assertThat(outcome.run().fileName()).isEqualTo("ceny.csv");
        assertThat(outcome.run().lines()).extracting(line -> line.row().pimId()).containsExactly("pim-1", "pim-3");
        assertThat(outcome.run().changedCount()).isEqualTo(1);
        assertThat(outcome.run().rejectedCount()).isEqualTo(1);
        assertThat(outcome.run().unchangedCount()).isEqualTo(1);
    }

    @Test
    void aProductEditedMeanwhileIsRejectedAndTheOthersAreSaved() {
        // given
        Product second = product("pim-2", 10, 0, null);
        Product third = product("pim-3", 10, 0, null);
        products(product, second, third);
        doNothing().when(productRepository).save(any());
        doThrow(new ConditionalCheckFailedException("version")).when(productRepository).save(second);

        // when
        PriceImportRun run = service.confirm(store, catalog, "ceny.csv", List.of(
                row(2, "gpu", "pim-1", "120", "", ""), row(3, "gpu", "pim-2", "20", "", ""),
                row(4, "gpu", "pim-3", "30", "", ""))).run();

        // then
        verify(productRepository).save(product);
        verify(productRepository).save(third);
        assertThat(run.lines()).extracting(PriceImportLine::rejection)
                .containsExactly(null, PriceImportRejection.CHANGED_MEANWHILE, null);
    }

    @Test
    void anotherFailedSaveIsRejectedToo() {
        // given
        doThrow(new IllegalStateException("throttled")).when(productRepository).save(product);

        // when
        PriceImportRun run = service.confirm(store, catalog, "ceny.csv",
                List.of(row(2, "gpu", "pim-1", "120", "", ""))).run();

        // then
        assertThat(run.lines()).extracting(PriceImportLine::rejection).containsExactly(PriceImportRejection.SAVE_FAILED);
    }

    @Test
    void aFailedHistoryLeavesThePricesSaved() {
        // given
        when(history.save(any(), any(), any())).thenThrow(new IllegalStateException("s3"));

        // when
        PriceImportService.Outcome outcome = service.confirm(store, catalog, "ceny.csv",
                List.of(row(2, "gpu", "pim-1", "120", "", "")));

        // then
        verify(productRepository).save(product);
        assertThat(outcome.importId()).isNull();
        assertThat(outcome.run().changedCount()).isEqualTo(1);
    }

    @Test
    void theSameConfirmationSentAgainSavesAndRecordsNothing() {
        // given
        List<PriceFileRow> rows = List.of(row(2, "gpu", "pim-1", "120", "", ""));
        service.confirm(store, catalog, "ceny.csv", rows);

        // when / then
        assertThatThrownBy(() -> service.confirm(store, catalog, "ceny.csv", rows))
                .isInstanceOfSatisfying(PriceFileException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("catalog.prices.error.nothing"));
        verify(productRepository).save(any());
        verify(history).save(any(), any(), any());
    }

    @Test
    void refusesMoreThanThreeThousandChanges() {
        // given
        List<Product> many = new ArrayList<>();
        List<PriceFileRow> rows = new ArrayList<>();
        for (int i = 0; i <= 3000; i++) {
            many.add(product("many-" + i, 10, 0, null));
            rows.add(row(i + 2, "gpu", "many-" + i, "20", "", ""));
        }
        products(many.toArray(Product[]::new));

        // when / then
        assertThatThrownBy(() -> service.confirm(store, catalog, "ceny.csv", rows))
                .isInstanceOfSatisfying(PriceFileException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("catalog.prices.error.tooMany"));
        verify(productRepository, never()).save(any());
    }

    @Test
    void theDownloadHoldsOnlyProductsWithSomethingSetUnlessAllAreAskedFor() {
        // given
        products(product("min", 100, 0, null), product("max", 0, 150, null), product("suppliers", 0, 0, "Acme"),
                product("nothing", 0, 0, null));

        // when
        List<PriceFileRow> set = PriceFile.parse(PriceFile.decode(service.currentPrices(catalog, false)));
        List<PriceFileRow> all = PriceFile.parse(PriceFile.decode(service.currentPrices(catalog, true)));

        // then
        assertThat(set).extracting(PriceFileRow::pimId).containsExactly("min", "max", "suppliers");
        assertThat(all).extracting(PriceFileRow::pimId).containsExactly("min", "max", "suppliers", "nothing");
    }

    @Test
    void theDownloadHoldsDisabledProductsButNoneWithoutAPimEntryOrOfAnAutomaticCategory() {
        // given
        Product disabled = product("pim-2", 0, 0, null);
        disabled.setEnabled(false);
        products(product, disabled, product(null, 5, 0, null));

        // when
        List<PriceFileRow> rows = PriceFile.parse(PriceFile.decode(service.currentPrices(catalog, true)));

        // then
        assertThat(rows).extracting(PriceFileRow::pimId).containsExactly("pim-1", "pim-2");
        verify(productRepository, never()).findAll("auto");
    }

    private PriceImportLine preview(String min, String max, String suppliers) {
        return preview(row(2, "gpu", "pim-1", min, max, suppliers));
    }

    private PriceImportLine preview(PriceFileRow row) {
        List<PriceImportLine> lines = service.preview(store, catalog, List.of(row));
        assertThat(lines).hasSize(1);
        return lines.get(0);
    }

    private static void assertChanged(PriceImportLine line, PriceValues expected) {
        assertThat(line.rejection()).isNull();
        assertThat(line.status()).isEqualTo(PriceImportLine.Status.CHANGED);
        assertThat(line.next()).isEqualTo(expected);
    }

    private static void assertRejected(PriceImportLine line, PriceImportRejection expected) {
        assertThat(line.status()).isEqualTo(PriceImportLine.Status.REJECTED);
        assertThat(line.rejection()).isEqualTo(expected);
    }

    private static PriceFileRow row(int line, String categoryId, String pimId, String min, String max, String suppliers) {
        return new PriceFileRow(line, categoryId, pimId, min, max, suppliers);
    }

    private void products(Product... products) {
        lenient().when(productRepository.findAll("gpu")).thenReturn(Arrays.asList(products));
    }

    private static CategoryDefinition category(String id, CategoryDefinitionType type) {
        CategoryDefinition category = new CategoryDefinition().withName(id);
        category.setCategoryId(id);
        category.setType(type);
        return category;
    }

    private static Product product(String pimId, int min, int max, String suppliers) {
        Product product = new Product("gpu");
        product.setPimId(pimId);
        product.setName("Product " + pimId);
        product.setAvailabilityType(ProductAvailabilityType.BasedOnSupply);
        product.setSuggestedRetailPrice(min);
        product.setMaxRetailPrice(max);
        product.setMaxRetailPriceSuppliers(suppliers);
        return product;
    }
}
