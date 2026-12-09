package pl.commercelink.web.catalog;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProductPimLinkTest {

    private static final String STORE = "s1";
    private static final String CATEGORY = "c1";
    private static final String E1 = "5900000000011";
    private static final String E2 = "5900000000022";
    private static final String E3 = "5900000000033";

    private final ProductRepository productRepository = mock(ProductRepository.class);
    private final BrandMapper brandMapper = mock(BrandMapper.class);
    private final List<Product> products = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(productRepository.findAll(CATEGORY)).thenReturn(products);
        when(brandMapper.unifyBrand(anyString())).thenAnswer(invocation -> "unified " + invocation.getArgument(0));
    }

    @Test
    void blankIdIsRefused() {
        Product product = product("p1", null, E1, "A1");

        ProductPimLink.Outcome outcome = link(product, "   ", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

        assertThat(outcome.error()).isEqualTo(ProductPimLink.BLANK);
        assertThat(outcome.linked()).isFalse();
        verify(productRepository, never()).save(any());
    }

    @Test
    void unknownIdIsRefused() {
        Product product = product("p1", null, E1, "A1");

        ProductPimLink.Outcome outcome = link(product, "nope", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

        assertThat(outcome.error()).isEqualTo(ProductPimLink.UNKNOWN);
        assertThat(product.getPimId()).isNull();
        verify(productRepository, never()).save(any());
    }

    @Test
    void entryOfAnotherStoreIsRefusedAsUnknown() {
        Product product = product("p1", null, E1, "A1");

        ProductPimLink.Outcome outcome = link(product, "X", ScopedPimCatalog.storeEntry("X", "other", E2, "M2", "cat"));

        assertThat(outcome.error()).isEqualTo(ProductPimLink.UNKNOWN);
        verify(productRepository, never()).save(any());
    }

    @Test
    void globalEntryIsLinkedAndGivesItsCodes() {
        Product product = product("p1", null, E1, "A1");

        ProductPimLink.Outcome outcome = link(product, "G1", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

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
        Product product = product("p1", null, E1, "A1");

        ProductPimLink.Outcome outcome = link(product, "X", ScopedPimCatalog.storeEntry("X", STORE, E2, "M2", "cat"));

        assertThat(outcome.linked()).isTrue();
        assertThat(product.getPimId()).isEqualTo("X");
    }

    @Test
    void linkTrimsTheTypedId() {
        Product product = product("p1", null, E1, "A1");

        ProductPimLink.Outcome outcome = link(product, " G1\n", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

        assertThat(outcome.linked()).isTrue();
        assertThat(product.getPimId()).isEqualTo("G1");
    }

    @Test
    void globalIdOfAClonedEntryLinksToTheStoresClone() {
        Product product = product("p1", null, E1, "A1");

        ProductPimLink.Outcome outcome = link(product, "G1",
                ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"),
                ScopedPimCatalog.cloneEntry("C1", STORE, "G1", E3, "M3", "cat"));

        assertThat(outcome.linked()).isTrue();
        assertThat(product.getPimId()).isEqualTo("C1");
        assertThat(product.getEan()).isEqualTo(E3);
    }

    @Test
    void productKeepsItsEanWhenTheEntryHoldsItInAnotherForm() {
        // a product's codes are unified by its setters; an entry may hold the same code with a leading zero or a space
        Product product = product("p1", null, E2, "M2");

        link(product, "G1", entry("G1", List.of(E1, "0" + E2), List.of("M1", "m 2")));

        assertThat(product.getEan()).isEqualTo(E2);
        assertThat(product.getManufacturerCode()).isEqualTo("M2");
    }

    @Test
    void productTakesTheFirstEanWhenItsOwnIsNotInTheEntry() {
        Product product = product("p1", null, E3, "A1");

        link(product, "G1", entry("G1", List.of(E1, E2), List.of("M1", "M2")));

        assertThat(product.getEan()).isEqualTo(E1);
        assertThat(product.getManufacturerCode()).isEqualTo("M1");
    }

    @Test
    void entryWithoutCodesLeavesTheProductsCodes() {
        Product product = product("p1", null, E1, "A1");

        ProductPimLink.Outcome outcome = link(product, "G1", entry("G1", List.of(), List.of()));

        assertThat(outcome.linked()).isTrue();
        assertThat(product.getPimId()).isEqualTo("G1");
        assertThat(product.getEan()).isEqualTo(E1);
        assertThat(product.getManufacturerCode()).isEqualTo("A1");
    }

    @Test
    void entryTakenByAnotherProductOfTheCategoryIsRefused() {
        Product product = product("p1", null, E1, "A1");
        product("p2", "G1", E3, "A3");

        ProductPimLink.Outcome outcome = link(product, "C1",
                ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"),
                ScopedPimCatalog.cloneEntry("C1", STORE, "G1", E2, "M2", "cat"));

        assertThat(outcome.error()).isEqualTo(ProductPimLink.TAKEN);
        assertThat(product.getPimId()).isNull();
        verify(productRepository, never()).save(any());
    }

    @Test
    void eanTakenByAnotherProductOfTheCategoryIsRefused() {
        Product product = product("p1", null, E1, "A1");
        product("p2", null, E2, "A3");

        ProductPimLink.Outcome outcome = link(product, "G1", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

        assertThat(outcome.error()).isEqualTo(ProductPimLink.DUPLICATE);
        assertThat(product.getEan()).isEqualTo(E1);
        verify(productRepository, never()).save(any());
    }

    @Test
    void sameIdAgainRefreshesTheCodes() {
        Product product = product("p1", "G1", E1, "A1");

        ProductPimLink.Outcome outcome = link(product, "G1", ScopedPimCatalog.globalEntry("G1", E2, "M2", "cat"));

        assertThat(outcome.linked()).isTrue();
        assertThat(product.getEan()).isEqualTo(E2);
        assertThat(product.getManufacturerCode()).isEqualTo("M2");
        verify(productRepository).save(product);
    }

    @Test
    void blankBrandOfTheEntryKeepsTheProductsBrand() {
        Product product = product("p1", null, E1, "A1");
        product.setBrand("Own");
        PimEntry entry = new PimEntry("G1", ScopedPimCatalog.identifiers(E2, "M2"), " ", "Name", "cat", null, true, 1, 1);

        link(product, "G1", entry);

        assertThat(product.getBrand()).isEqualTo("Own");
    }

    @Test
    void detachClearsThePimIdAndKeepsTheCodes() {
        Product product = product("p1", "G1", E1, "A1");
        product.setBrand("Own");

        new ProductPimLink(new StorePimAliases(ScopedPimCatalog.of()), productRepository, brandMapper).detach(product);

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
