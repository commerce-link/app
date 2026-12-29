package pl.commercelink.web;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import org.thymeleaf.context.Context;
import pl.commercelink.products.ProductCatalog;
import pl.commercelink.products.priceimport.PriceFile;
import pl.commercelink.products.priceimport.PriceFileException;
import pl.commercelink.products.priceimport.PriceFileRow;
import pl.commercelink.products.priceimport.PriceImportHistory;
import pl.commercelink.products.priceimport.PriceImportLine;
import pl.commercelink.products.priceimport.PriceImportRejection;
import pl.commercelink.products.priceimport.PriceImportRun;
import pl.commercelink.products.priceimport.PriceImportService;
import pl.commercelink.products.priceimport.PriceValues;
import pl.commercelink.starter.security.model.CustomUser;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;
import pl.commercelink.web.catalog.CatalogAccess;
import pl.commercelink.web.settings.SettingsFlash;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@ExtendWith(MockitoExtension.class)
class CatalogPriceImportControllerTest {

    private static final String STORE_ID = "store-1";
    private static final String PRICES = "/dashboard/catalogs/c1/prices";
    private static final String CSV = "categoryId;pimId;minGrossPrice;maxGrossPrice;maxGrossSuppliers\ngpu;pim-1;120;;\n";
    private static final PriceImportLine CHANGED = new PriceImportLine(new PriceFileRow(2, "gpu", "pim-1", "120", "", ""),
            "product-1", "RTX 5070", new PriceValues(100, 150, "Acme"), new PriceValues(120, 150, "Acme"), null);
    private static final PriceImportLine REJECTED = new PriceImportLine(new PriceFileRow(3, "gpu", "pim-9", "199,99", "", ""),
            null, null, null, null, PriceImportRejection.UNKNOWN_PRODUCT);
    private static final PriceImportLine UNCHANGED = new PriceImportLine(new PriceFileRow(4, "gpu", "pim-3", "10", "", ""),
            "product-3", "GTX 1050", new PriceValues(10, 0, ""), null, null);
    private static final String PRODUCT_HREF = "/dashboard/catalogs/c1/category/gpu/products/product-1";
    private static final PriceImportRun RUN = PriceImportRun.of("ceny.csv", List.of(CHANGED, REJECTED, UNCHANGED));

    @Mock
    private CatalogAccess access;
    @Mock
    private StoresRepository storesRepository;
    @Mock
    private PriceImportService priceImports;
    @Mock
    private PriceImportHistory history;
    @Mock
    private MessageSource messageSource;

    private final Store store = new Store();
    private final ProductCatalog catalog = new ProductCatalog(STORE_ID, "Parts");
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        CustomUser user = new CustomUser(null, null, Map.of("storeId", STORE_ID, "role", "ADMIN"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        lenient().when(messageSource.getMessage(anyString(), any(), any())).thenAnswer(call -> call.getArgument(0));
        lenient().when(access.requireCatalog(STORE_ID, "c1")).thenReturn(catalog);
        lenient().when(storesRepository.findById(STORE_ID)).thenReturn(store);
        mvc = MockMvcBuilders.standaloneSetup(new CatalogPriceImportController(access, storesRepository, priceImports,
                history, messageSource)).build();
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void downloadsTheCurrentPricesAsAFile() throws Exception {
        // given
        when(priceImports.currentPrices(catalog, false)).thenReturn(CSV.getBytes(StandardCharsets.UTF_8));
        when(priceImports.currentPrices(catalog, true)).thenReturn("all".getBytes(StandardCharsets.UTF_8));

        // when / then
        mvc.perform(get(PRICES + "/file")).andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"prices-" + catalog.getCatalogId() + ".csv\""))
                .andExpect(content().bytes(CSV.getBytes(StandardCharsets.UTF_8)));
        mvc.perform(get(PRICES + "/file").param("all", "true")).andExpect(status().isOk())
                .andExpect(content().string("all"));
    }

    @Test
    void aCatalogOfAnotherStoreIsNotFoundOnEveryAddress() throws Exception {
        // given
        when(access.requireCatalog(STORE_ID, "foreign")).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));
        String foreign = "/dashboard/catalogs/foreign/prices";

        // when / then
        mvc.perform(get(foreign)).andExpect(status().isNotFound());
        mvc.perform(get(foreign + "/file")).andExpect(status().isNotFound());
        mvc.perform(get(foreign + "/imports/8213415334_2026-08-13_01-31-05")).andExpect(status().isNotFound());
        mvc.perform(multipart(foreign).file(file(CSV))).andExpect(status().isNotFound());
        mvc.perform(post(foreign + "/confirm").param("content", CSV)).andExpect(status().isNotFound());
        verifyNoInteractions(priceImports, history);
    }

    @Test
    void anUploadShowsThePreviewWithoutTheUnchangedRowsAndSavesNothing() throws Exception {
        // given
        when(priceImports.preview(store, catalog, PriceFile.parse(CSV))).thenReturn(List.of(CHANGED, REJECTED, UNCHANGED));

        // when / then
        mvc.perform(multipart(PRICES).file(file(CSV))).andExpect(status().isOk())
                .andExpect(view().name("catalog/price-import-preview"))
                .andExpect(model().attribute("run", RUN))
                .andExpect(model().attribute("productHrefs", Map.of("product-1", PRODUCT_HREF)))
                .andExpect(model().attribute("content", CSV));
        verify(priceImports, never()).confirm(any(), any(), any(), any());
    }

    @Test
    void aFileThatCannotBeImportedReturnsToThePageWithAMessage() throws Exception {
        // when / then
        assertRefused(file(""), "catalog.prices.error.file");
        assertRefused(file("categoryId;pimId\na;b\n"), "catalog.prices.error.columns");
        assertRefused(file("x".repeat(PriceFile.MAX_BYTES + 1)), "catalog.prices.error.tooLarge");
        mvc.perform(post(PRICES + "/confirm").param("content", "damaged")).andExpect(redirectedUrl(PRICES))
                .andExpect(flash().attribute("catalogError", "catalog.prices.error.columns"));
        verifyNoInteractions(priceImports);
    }

    @Test
    void confirmingLeadsToTheResultOfTheImport() throws Exception {
        // given
        when(priceImports.confirm(store, catalog, "ceny.csv", PriceFile.parse(CSV)))
                .thenReturn(new PriceImportService.Outcome(RUN, "import-1"));

        // when / then
        mvc.perform(post(PRICES + "/confirm").param("fileName", "ceny.csv").param("content", CSV))
                .andExpect(redirectedUrl(PRICES + "/imports/import-1"))
                .andExpect(flash().attribute(SettingsFlash.SAVED_MESSAGE, "catalog.prices.saved"));
    }

    @Test
    void anImportThatSavedNothingIsNotAnnouncedAsSaved() throws Exception {
        // given
        when(priceImports.confirm(any(), any(), any(), any())).thenReturn(new PriceImportService.Outcome(
                PriceImportRun.of("ceny.csv", List.of(REJECTED)), "import-1"));

        // when / then
        mvc.perform(post(PRICES + "/confirm").param("content", CSV)).andExpect(redirectedUrl(PRICES + "/imports/import-1"))
                .andExpect(flash().attribute("catalogWarning", "catalog.prices.noneSaved"));
    }

    @Test
    void anImportMissingFromTheHistoryIsReportedOnThePage() throws Exception {
        // given
        when(priceImports.confirm(any(), any(), any(), any())).thenReturn(new PriceImportService.Outcome(RUN, null));

        // when / then
        mvc.perform(post(PRICES + "/confirm").param("content", CSV)).andExpect(redirectedUrl(PRICES))
                .andExpect(flash().attribute("catalogWarning", "catalog.prices.savedWithoutHistory"));
    }

    @Test
    void aRefusedConfirmationSaysWhy() throws Exception {
        // given
        when(priceImports.confirm(any(), any(), any(), any())).thenThrow(new PriceFileException("catalog.prices.error.nothing"));

        // when / then
        mvc.perform(post(PRICES + "/confirm").param("content", CSV)).andExpect(redirectedUrl(PRICES))
                .andExpect(flash().attribute("catalogError", "catalog.prices.error.nothing"));
    }

    @Test
    void theResultLeadsToItsProducts() throws Exception {
        // given
        when(history.find(STORE_ID, "c1", "import-1")).thenReturn(Optional.of(RUN));

        // when / then
        mvc.perform(get(PRICES + "/imports/import-1")).andExpect(view().name("catalog/price-import-run"))
                .andExpect(model().attribute("productHrefs", Map.of("product-1", PRODUCT_HREF)));
    }

    @Test
    void onlyARowWithAProductIsALink() {
        // when
        String html = preview(3000);

        // then
        assertThat(html).containsOnlyOnce("/products/").contains("href=\"" + PRODUCT_HREF + "\"");
    }

    @Test
    void anUnknownImportIsNotFound() throws Exception {
        // given
        when(history.find(STORE_ID, "c1", "import-1")).thenReturn(Optional.empty());

        // when / then
        mvc.perform(get(PRICES + "/imports/import-1")).andExpect(status().isNotFound());
    }

    @Test
    void thePageListsTheImports() {
        // given
        Context context = context();
        context.setVariable("catalog", catalog);
        context.setVariable("backHref", "/dashboard/catalogs/c1");
        context.setVariable("fileHref", PRICES + "/file");
        context.setVariable("maxBytes", PriceFile.MAX_BYTES);
        context.setVariable("imports", List.of(new PriceImportHistory.Entry("8213415334_2026-08-13_01-31-05", "ceny.csv", 5, 2)));

        // when
        String html = EnglishFragmentTemplateEngine.create().process("catalog/price-import", context);

        // then
        assertThat(html).contains(PRICES + "/file\"").contains(PRICES + "/file?all=true\"").contains(PRICES + "/imports/8213415334_2026-08-13_01-31-05")
                .contains("ceny.csv").contains("Changed: 5 · Rejected: 2").doesNotContain("??");
    }

    @Test
    void thePreviewShowsOldAndNewValuesAndCarriesTheFile() {
        // when
        String html = preview(3000);

        // then
        assertThat(html).contains("RTX 5070").contains(">120<").contains("was: 100").contains(">199,99<")
                .contains("This category has no product with this pimId.").contains(PRICES + "/confirm")
                .contains("gpu;pim-1;120;;").doesNotContain("was: 150").doesNotContain("??");
    }

    @Test
    void aPreviewWithTooManyChangesCannotBeConfirmed() {
        // when
        String html = preview(0);

        // then
        assertThat(html).contains("One import can change at most 0 products").doesNotContain(PRICES + "/confirm");
    }

    @Test
    void theResultShowsTheChangedAndRejectedRowsAndCountsTheOthers() {
        // given
        Context context = context();
        context.setVariable("run", RUN);
        context.setVariable("timestamp", "2026-08-13 01:31:05");

        // when
        String html = EnglishFragmentTemplateEngine.create().process("catalog/price-import-run", context);

        // then
        assertThat(html).contains("RTX 5070").contains("pim-9").contains("Unchanged: 1")
                .doesNotContain("GTX 1050").doesNotContain("??");
    }

    private void assertRefused(MockMultipartFile file, String message) throws Exception {
        mvc.perform(multipart(PRICES).file(file)).andExpect(redirectedUrl(PRICES))
                .andExpect(flash().attribute("catalogError", message));
    }

    private static MockMultipartFile file(String content) {
        return new MockMultipartFile("file", "ceny.csv", "text/csv", content.getBytes(StandardCharsets.UTF_8));
    }

    private static Context context() {
        Context context = new Context();
        context.setVariable("pricesHref", PRICES);
        context.setVariable("productHrefs", Map.of("product-1", PRODUCT_HREF));
        return context;
    }

    private static String preview(int maxChanges) {
        Context context = context();
        context.setVariable("run", RUN);
        context.setVariable("content", CSV);
        context.setVariable("maxChanges", maxChanges);
        context.setVariable("confirmHref", PRICES + "/confirm");
        return EnglishFragmentTemplateEngine.create().process("catalog/price-import-preview", context);
    }
}
