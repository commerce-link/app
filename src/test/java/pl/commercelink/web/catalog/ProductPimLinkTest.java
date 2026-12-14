package pl.commercelink.web.catalog;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import pl.commercelink.pim.ScopedPimCatalog;
import pl.commercelink.pim.api.PimEntry;
import pl.commercelink.pim.api.PimIdentifier;
import pl.commercelink.pim.api.PimIdentifierType;
import pl.commercelink.products.Product;
import pl.commercelink.products.ProductRepository;
import pl.commercelink.products.brand.BrandMapper;
import pl.commercelink.products.information.StorePimAliases;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ProductPimLinkTest {

    private static final String STORE = "s1";
    private static final String CATEGORY = "c1";
    private static final String E1 = "5900000000011";
    private static final String E2 = "5900000000022";
    private static final String E3 = "5900000000033";

    @Mock
    private ProductRepository productRepository;
    @Mock
    private BrandMapper brandMapper;
    private final List<Product> products = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(productRepository.findAll(CATEGORY)).thenReturn(products);
        when(brandMapper.unifyBrand(anyString())).thenAnswer(invocation -> "unified " + invocation.getArgument(0));
    }

    @Test
    void blankIdIsRefused() {
        // given
        Product product = product("p1", null, E1, "A1");

        // when
        ProductPimLink.Outcome outcome = link(product, "   ", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

        // then
        assertThat(outcome.error()).isEqualTo(ProductPimLink.BLANK);
        assertThat(outcome.linked()).isFalse();
        verify(productRepository, never()).save(any());
    }

    @Test
    void unknownIdIsRefused() {
        // given
        Product product = product("p1", null, E1, "A1");

        // when
        ProductPimLink.Outcome outcome = link(product, "nope", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

        // then
        assertThat(outcome.error()).isEqualTo(ProductPimLink.UNKNOWN);
        assertThat(product.getPimId()).isNull();
        verify(productRepository, never()).save(any());
    }

    @Test
    void entryOfAnotherStoreIsRefusedAsUnknown() {
        // given
        Product product = product("p1", null, E1, "A1");

        // when
        ProductPimLink.Outcome outcome = link(product, "X", ScopedPimCatalog.storeEntry("X", "other", E2, "M2", "cat"));

        // then
        assertThat(outcome.error()).isEqualTo(ProductPimLink.UNKNOWN);
        verify(productRepository, never()).save(any());
    }

    @Test
    void globalEntryIsLinkedAndGivesItsCodes() {
        // given
        Product product = product("p1", null, E1, "A1");

        // when
        ProductPimLink.Outcome outcome = link(product, "G1", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

        // then
        assertThat(outcome.linked()).isTrue();
        assertThat(outcome.entry().pimId()).isEqualTo("G1");
        assertThat(product.getPimId()).isEqualTo("G1");
        assertThat(product.getEan()).isEqualTo(E2);
        assertThat(product.getManufacturerCode()).isEqualTo("M2");
        assertThat(product.getBrand()).isEqualTo("unified Brand");
        verify(productRepository).save(product);
    }

    @Test
    void ownEntryIsLinked() {
        // given
        Product product = product("p1", null, E1, "A1");

        // when
        ProductPimLink.Outcome outcome = link(product, "X", ScopedPimCatalog.storeEntry("X", STORE, E2, "M2", "cat"));

        // then
        assertThat(outcome.linked()).isTrue();
        assertThat(product.getPimId()).isEqualTo("X");
    }

    @Test
    void linkTrimsTheTypedId() {
        // given
        Product product = product("p1", null, E1, "A1");

        // when
        ProductPimLink.Outcome outcome = link(product, " G1\n", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

        // then
        assertThat(outcome.linked()).isTrue();
        assertThat(product.getPimId()).isEqualTo("G1");
    }

    @Test
    void globalIdOfAClonedEntryLinksToTheStoresClone() {
        // given
        Product product = product("p1", null, E1, "A1");

        // when
        ProductPimLink.Outcome outcome = link(product, "G1",
                ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"),
                ScopedPimCatalog.cloneEntry("C1", STORE, "G1", E3, "M3", "cat"));

        // then
        assertThat(outcome.linked()).isTrue();
        assertThat(product.getPimId()).isEqualTo("C1");
        assertThat(product.getEan()).isEqualTo(E3);
    }

    @Test
    void productKeepsItsEanWhenTheEntryHoldsItInAnotherForm() {
        // given
        // a product's codes are unified by its setters; an entry may hold the same code with a leading zero or a space
        Product product = product("p1", null, E2, "M2");

        // when
        link(product, "G1", entry("G1", List.of(E1, "0" + E2), List.of("M1", "m 2")));

        // then
        assertThat(product.getEan()).isEqualTo(E2);
        assertThat(product.getManufacturerCode()).isEqualTo("M2");
    }

    @Test
    void productTakesTheFirstEanWhenItsOwnIsNotInTheEntry() {
        // given
        Product product = product("p1", null, E3, "A1");

        // when
        link(product, "G1", entry("G1", List.of(E1, E2), List.of("M1", "M2")));

        // then
        assertThat(product.getEan()).isEqualTo(E1);
        assertThat(product.getManufacturerCode()).isEqualTo("M1");
    }

    @Test
    void entryWithoutCodesLeavesTheProductsCodes() {
        // given
        Product product = product("p1", null, E1, "A1");

        // when
        ProductPimLink.Outcome outcome = link(product, "G1", entry("G1", List.of(), List.of()));

        // then
        assertThat(outcome.linked()).isTrue();
        assertThat(product.getPimId()).isEqualTo("G1");
        assertThat(product.getEan()).isEqualTo(E1);
        assertThat(product.getManufacturerCode()).isEqualTo("A1");
    }

    @Test
    void entryTakenByAnotherProductOfTheCategoryIsRefused() {
        // given
        Product product = product("p1", null, E1, "A1");
        product("p2", "G1", E3, "A3");

        // when
        ProductPimLink.Outcome outcome = link(product, "C1",
                ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"),
                ScopedPimCatalog.cloneEntry("C1", STORE, "G1", E2, "M2", "cat"));

        // then
        assertThat(outcome.error()).isEqualTo(ProductPimLink.TAKEN);
        assertThat(product.getPimId()).isNull();
        verify(productRepository, never()).save(any());
    }

    @Test
    void eanTakenByAnotherProductOfTheCategoryIsRefused() {
        // given
        Product product = product("p1", null, E1, "A1");
        product("p2", null, E2, "A3");

        // when
        ProductPimLink.Outcome outcome = link(product, "G1", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

        // then
        assertThat(outcome.error()).isEqualTo(ProductPimLink.DUPLICATE);
        assertThat(product.getEan()).isEqualTo(E1);
        verify(productRepository, never()).save(any());
    }

    @Test
    void sameIdAgainRefreshesTheCodes() {
        // given
        Product product = product("p1", "G1", E1, "A1");

        // when
        ProductPimLink.Outcome outcome = link(product, "G1", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

        // then
        assertThat(outcome.linked()).isTrue();
        assertThat(product.getEan()).isEqualTo(E2);
        assertThat(product.getManufacturerCode()).isEqualTo("M2");
        verify(productRepository).save(product);
    }

    @Test
    void blankBrandOfTheEntryKeepsTheProductsBrand() {
        // given
        Product product = product("p1", null, E1, "A1");
        product.setBrand("Own");
        PimEntry entry = new PimEntry("G1", ScopedPimCatalog.identifiers(E2, "M2"), " ", "Name", "cat", null, true, 1, 1);

        // when
        link(product, "G1", entry);

        // then
        assertThat(product.getBrand()).isEqualTo("Own");
    }

    @Test
    void productTakesThePrimaryCodesOfTheEntryBeforeItsFirst() {
        // given
        Product product = product("p1", null, E3, "A1");
        PimEntry entry = new PimEntry("G1", List.of(
                new PimIdentifier(E1, PimIdentifierType.GTIN),
                new PimIdentifier(E2, PimIdentifierType.GTIN, true),
                new PimIdentifier("M1", PimIdentifierType.MPN),
                new PimIdentifier("M2", PimIdentifierType.MPN, true)), "Brand", "Global G1", "cat", null, true, 1, 1);

        // when
        link(product, "G1", entry);

        // then
        assertThat(product.getEan()).isEqualTo(E2);
        assertThat(product.getManufacturerCode()).isEqualTo("M2");
    }

    @Test
    void blankCodesOfTheEntryLeaveTheProductsCodes() {
        // given
        Product product = product("p1", null, E1, "A1");

        // when
        link(product, "G1", entry("G1", List.of(" "), List.of("")));

        // then
        assertThat(product.getEan()).isEqualTo(E1);
        assertThat(product.getManufacturerCode()).isEqualTo("A1");
    }

    @Test
    void sameIdWithUnchangedCodesSaysNothingChanged() {
        // given: the index copy of this instance still holds the codes the product already has
        Product product = product("p1", "G1", E2, "M2");
        product.setBrand("unified Brand");

        // when
        ProductPimLink.Outcome outcome = link(product, "G1", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

        // then
        assertThat(outcome.linked()).isTrue();
        assertThat(outcome.changed()).isFalse();
    }

    @Test
    void newCodesAreReportedAsAChange() {
        // given
        Product product = product("p1", "G1", E1, "A1");

        // when
        ProductPimLink.Outcome outcome = link(product, "G1", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

        // then
        assertThat(outcome.changed()).isTrue();
    }

    @Test
    void productAlreadyHoldingTheEntrysEanIsNotItsOwnDuplicate() {
        // given
        Product product = product("p1", null, E2, "A1");
        product("p2", null, E3, "B1");

        // when
        ProductPimLink.Outcome outcome = link(product, "G1", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

        // then
        assertThat(outcome.linked()).isTrue();
    }

    @Test
    void detachClearsThePimIdAndKeepsTheCodes() {
        // given
        Product product = product("p1", "G1", E1, "A1");
        product.setBrand("Own");

        // when
        new ProductPimLink(new StorePimAliases(ScopedPimCatalog.of()), productRepository, brandMapper).detach(product);

        // then
        assertThat(product.getPimId()).isNull();
        assertThat(product.getEan()).isEqualTo(E1);
        assertThat(product.getManufacturerCode()).isEqualTo("A1");
        assertThat(product.getBrand()).isEqualTo("Own");
        verify(productRepository).save(product);
    }

    private ProductPimLink.Outcome link(Product product, String typed, PimEntry... entries) {
        return new ProductPimLink(new StorePimAliases(ScopedPimCatalog.of(entries)), productRepository, brandMapper)
                .link(STORE, product, typed);
    }

    private static PimEntry entry(String pimId, List<String> gtins, List<String> mpns) {
        List<PimIdentifier> identifiers = new ArrayList<>();
        gtins.forEach(gtin -> identifiers.add(new PimIdentifier(gtin, PimIdentifierType.GTIN)));
        mpns.forEach(mpn -> identifiers.add(new PimIdentifier(mpn, PimIdentifierType.MPN)));
        return new PimEntry(pimId, identifiers, "Brand", "Global " + pimId, "cat", null, true, 1000, 1200);
    }

    private Product product(String productId, String pimId, String ean, String manufacturerCode) {
        Product product = new Product();
        product.setCategoryId(CATEGORY);
        product.setProductId(productId);
        product.setPimId(pimId);
        product.setEan(ean);
        product.setManufacturerCode(manufacturerCode);
        products.add(product);
        return product;
    }
}
