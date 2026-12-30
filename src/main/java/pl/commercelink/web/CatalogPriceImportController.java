package pl.commercelink.web;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import pl.commercelink.products.ProductCatalog;
import pl.commercelink.products.priceimport.PriceFile;
import pl.commercelink.products.priceimport.PriceFileException;
import pl.commercelink.products.priceimport.PriceImportHistory;
import pl.commercelink.products.priceimport.PriceImportLine;
import pl.commercelink.products.priceimport.PriceImportRun;
import pl.commercelink.products.priceimport.PriceImportService;
import pl.commercelink.starter.security.CustomSecurityContext;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;
import pl.commercelink.web.catalog.CatalogAccess;
import pl.commercelink.web.catalog.CatalogPaths;
import pl.commercelink.web.settings.SettingsFlash;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Minimum and maximum prices of a catalog's products from a CSV file: the upload is shown as a preview first and saved
 * only when confirmed. The preview is not stored: it carries the file's text, which the confirmation reads again.
 */
@Controller
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class CatalogPriceImportController {

    private static final int MAX_FILE_NAME = 200;

    private final CatalogAccess access;
    private final StoresRepository storesRepository;
    private final PriceImportService priceImports;
    private final PriceImportHistory history;
    private final MessageSource messageSource;

    @GetMapping("/dashboard/catalogs/{catalogId}/prices")
    public String page(@PathVariable String catalogId, Model model) {
        ProductCatalog catalog = requireCatalog(catalogId);
        model.addAttribute("catalog", catalog);
        model.addAttribute("backHref", CatalogPaths.catalog(catalogId));
        model.addAttribute("pricesHref", CatalogPaths.prices(catalogId));
        model.addAttribute("fileHref", CatalogPaths.pricesFile(catalogId));
        model.addAttribute("maxBytes", PriceFile.MAX_BYTES);
        model.addAttribute("imports", history.newest(storeId(), catalogId));
        return "catalog/price-import";
    }

    @GetMapping("/dashboard/catalogs/{catalogId}/prices/file")
    public ResponseEntity<byte[]> currentPrices(@PathVariable String catalogId,
                                                @RequestParam(defaultValue = "false") boolean all) {
        ProductCatalog catalog = requireCatalog(catalogId);
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"prices-" + catalog.getCatalogId() + ".csv\"")
                .body(priceImports.currentPrices(catalog, all));
    }

    @PostMapping("/dashboard/catalogs/{catalogId}/prices")
    public String preview(@PathVariable String catalogId, @RequestParam(required = false) MultipartFile file,
                          Model model, Locale locale, RedirectAttributes redirectAttributes) {
        ProductCatalog catalog = requireCatalog(catalogId);
        if (file == null || file.isEmpty()) {
            return refuse(catalogId, "catalog.prices.error.file", locale, redirectAttributes);
        }
        if (file.getSize() > PriceFile.MAX_BYTES) {
            return refuse(catalogId, "catalog.prices.error.tooLarge", locale, redirectAttributes);
        }
        String fileName = StringUtils.abbreviate(StringUtils.defaultString(file.getOriginalFilename()), MAX_FILE_NAME);
        PriceImportRun run;
        String content;
        try {
            content = PriceFile.decode(file.getBytes());
            run = PriceImportRun.of(fileName, priceImports.preview(requireStore(), catalog, PriceFile.parse(content)));
        } catch (PriceFileException e) {
            return refuse(catalogId, e.getMessageKey(), locale, redirectAttributes, e.getArguments());
        } catch (IOException e) {
            return refuse(catalogId, "catalog.prices.error.file", locale, redirectAttributes);
        }
        model.addAttribute("run", run);
        model.addAttribute("productHrefs", productHrefs(catalogId, run));
        model.addAttribute("content", content);
        model.addAttribute("maxChanges", PriceImportService.MAX_CHANGES);
        model.addAttribute("pricesHref", CatalogPaths.prices(catalogId));
        model.addAttribute("confirmHref", CatalogPaths.pricesConfirm(catalogId));
        return "catalog/price-import-preview";
    }

    @PostMapping("/dashboard/catalogs/{catalogId}/prices/confirm")
    public String confirm(@PathVariable String catalogId, @RequestParam(defaultValue = "") String fileName,
                          @RequestParam(defaultValue = "") String content, Locale locale,
                          RedirectAttributes redirectAttributes) {
        ProductCatalog catalog = requireCatalog(catalogId);
        PriceImportService.Outcome outcome;
        try {
            outcome = priceImports.confirm(requireStore(), catalog, StringUtils.abbreviate(fileName, MAX_FILE_NAME),
                    PriceFile.parse(content));
        } catch (PriceFileException e) {
            return refuse(catalogId, e.getMessageKey(), locale, redirectAttributes, e.getArguments());
        }
        Object[] counts = {outcome.run().changedCount(), outcome.run().rejectedCount()};
        if (outcome.importId() == null) {
            redirectAttributes.addFlashAttribute(CatalogsController.WARNING_FLASH,
                    messageSource.getMessage("catalog.prices.savedWithoutHistory", counts, locale));
            return "redirect:" + CatalogPaths.prices(catalogId);
        }
        if (outcome.run().changedCount() == 0) {
            redirectAttributes.addFlashAttribute(CatalogsController.WARNING_FLASH,
                    messageSource.getMessage("catalog.prices.noneSaved", null, locale));
            return "redirect:" + CatalogPaths.pricesImport(catalogId, outcome.importId());
        }
        SettingsFlash.onRedirect(redirectAttributes, messageSource.getMessage("catalog.prices.saved", counts, locale));
        return "redirect:" + CatalogPaths.pricesImport(catalogId, outcome.importId());
    }

    @GetMapping("/dashboard/catalogs/{catalogId}/prices/imports/{importId}")
    public String importDetails(@PathVariable String catalogId, @PathVariable String importId, Model model) {
        requireCatalog(catalogId);
        PriceImportRun run = history.find(storeId(), catalogId, importId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("run", run);
        model.addAttribute("productHrefs", productHrefs(catalogId, run));
        model.addAttribute("timestamp", PriceImportHistory.timestampOf(importId));
        model.addAttribute("pricesHref", CatalogPaths.prices(catalogId));
        return "catalog/price-import-run";
    }

    private static Map<String, String> productHrefs(String catalogId, PriceImportRun run) {
        return run.lines().stream()
                .filter(line -> line.productId() != null)
                .collect(Collectors.toMap(PriceImportLine::productId,
                        line -> CatalogPaths.product(catalogId, line.row().categoryId(), line.productId()),
                        (first, second) -> first));
    }

    private String refuse(String catalogId, String key, Locale locale, RedirectAttributes redirectAttributes,
                          Object... arguments) {
        redirectAttributes.addFlashAttribute(CatalogsController.ERROR_FLASH,
                messageSource.getMessage(key, arguments.length == 0 ? null : arguments, locale));
        return "redirect:" + CatalogPaths.prices(catalogId);
    }

    private ProductCatalog requireCatalog(String catalogId) {
        return access.requireCatalog(storeId(), catalogId);
    }

    private Store requireStore() {
        Store store = storesRepository.findById(storeId());
        if (store == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return store;
    }

    private static String storeId() {
        return CustomSecurityContext.getStoreId();
    }
}
