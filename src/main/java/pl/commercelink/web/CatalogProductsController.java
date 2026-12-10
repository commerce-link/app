package pl.commercelink.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import com.amazonaws.services.dynamodbv2.model.ConditionalCheckFailedException;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import pl.commercelink.inventory.Inventory;
import pl.commercelink.inventory.InventoryKey;
import pl.commercelink.inventory.InventoryView;
import pl.commercelink.inventory.MatchedInventory;
import pl.commercelink.inventory.supplier.SupplierLabelMap;
import pl.commercelink.inventory.supplier.SupplierLabels;
import pl.commercelink.pim.api.PimCatalog;
import pl.commercelink.pim.api.PimEntry;
import pl.commercelink.products.CatalogPlacement;
import pl.commercelink.products.CategoryDefinition;
import pl.commercelink.products.CategoryDefinitionType;
import pl.commercelink.products.MarketplaceDefinition;
import pl.commercelink.products.PimCategoryOptions;
import pl.commercelink.products.Product;
import pl.commercelink.products.ProductAvailabilityType;
import pl.commercelink.products.ProductCatalog;
import pl.commercelink.products.ProductRecommendation;
import pl.commercelink.products.ProductRecommendationEngine;
import pl.commercelink.products.ProductRepository;
import pl.commercelink.products.brand.BrandMapper;
import pl.commercelink.products.information.PimEntryRequester;
import pl.commercelink.starter.dynamodb.OptimisticLockingExecutor;
import pl.commercelink.starter.dynamodb.OptimisticLockingExhaustedException;
import pl.commercelink.starter.security.CustomSecurityContext;
import pl.commercelink.stores.MarketplaceIntegration;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;
import pl.commercelink.web.catalog.CatalogAccess;
import pl.commercelink.web.catalog.CatalogPaths;
import pl.commercelink.web.catalog.CategoryFilter;
import pl.commercelink.web.catalog.CategoryPageModel;
import pl.commercelink.web.catalog.CategoryTypeLabels;
import pl.commercelink.web.catalog.ProductPimLink;
import pl.commercelink.web.catalog.ProductRow;
import pl.commercelink.web.catalog.ProductStatus;
import pl.commercelink.web.catalog.ProductsAddReview;
import pl.commercelink.web.catalog.RecommendationRow;
import pl.commercelink.web.dtos.ProductForm;
import pl.commercelink.web.dtos.ProductsBulkAddForm;
import pl.commercelink.web.inventory.InventoryReturnTo;
import pl.commercelink.web.settings.ConfirmAction;
import pl.commercelink.web.settings.SettingsFlash;
import pl.commercelink.web.settings.SettingsPaths;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Products of a catalog category: the category page (the products table with its filters), the bulk actions on it,
 * adding products from the inventory (proposals, the review of their data, the save) and the page of one product.
 */
@Controller
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class CatalogProductsController {

    private static final String ALL = "all";

    /**
     * What the page shows without a filter in its address. The script starts from the address and drops a parameter
     * only when it is back at this default, so "Wszystkie" (and any other status) stays in the address across a reload.
     * The label group is declared so its value travels in the address, but never filled in here: the default is a
     * space-separated list of {@code group:value} pairs and a label may contain a space ("RTX 5080 Ti").
     */
    private static final String FILTER_DEFAULT = "status:" + CategoryFilter.DEFAULT_STATUS + " feature:" + ALL + " label:" + ALL;

    /** A category proposes hundreds of products and every one of them can be selected, well past Spring's default 256. */
    private static final int MAX_ADDED_PRODUCTS = 5000;

    private static final String PRODUCT_VIEW = "catalog/product";
    private static final String PRODUCT_FRAGMENT = PRODUCT_VIEW + " :: productForm";
    private static final String PIM_LINK_FRAGMENT = PRODUCT_VIEW + " :: pimLink";

    /** The id of the product form: the key of an error that belongs to the whole form, so the summary links to it. */
    private static final String PRODUCT_FORM = "product-form";

    /** The product being created is in the category already (same EAN or PIM entry). */
    private static final String DUPLICATE = "product.error.duplicate";

    private final CatalogAccess access;
    private final ProductRepository productRepository;
    private final StoresRepository storesRepository;
    private final ProductRecommendationEngine recommendationEngine;
    private final Inventory inventory;
    private final MarketplaceConnections marketplaces;
    private final PimCategoryOptions pimCategoryOptions;
    private final SupplierLabels supplierLabels;
    private final PimCatalog pimCatalog;
    private final BrandMapper brandMapper;
    private final MessageSource messageSource;
    private final OptimisticLockingExecutor optimisticLockingExecutor;
    private final CatalogPlacement catalogPlacement;
    private final ProductsAddReview review;
    private final PimEntryRequester pimEntryRequester;
    private final ProductPimLink pimLink;

    /**
     * Raised for the review form, whose list grows to one entry per selected proposal; Spring stops at 256 by default
     * and a category proposing more than that would answer a full selection with an error. Set for every binder of
     * this controller: the target is not known yet when the binder is initialised, and nothing else here binds a list.
     */
    @InitBinder
    void allowLargeSelections(WebDataBinder binder) {
        binder.setAutoGrowCollectionLimit(MAX_ADDED_PRODUCTS);
    }

    @GetMapping("/dashboard/catalogs/{catalogId}/category/{categoryId}")
    public String category(@PathVariable String catalogId, @PathVariable String categoryId,
                           @RequestParam(required = false) String status, @RequestParam(required = false) String feature,
                           @RequestParam(required = false) String label, @RequestParam(required = false) String q,
                           Model model) {
        ProductCatalog catalog = access.requireCatalog(storeId(), catalogId);
        CategoryDefinition category = access.requireCategory(catalog, categoryId);
        CategoryPageModel page = CategoryPageModel.of(rowsOf(catalog, category), category);
        model.addAttribute("catalog", catalog);
        model.addAttribute("category", category);
        model.addAttribute("page", page);
        model.addAttribute("statuses", ProductStatus.values());
        model.addAttribute("features", CategoryPageModel.FEATURES);
        model.addAttribute("filterDefault", FILTER_DEFAULT);
        // The filter the page was opened with, for the links to a product; the script keeps them in step with the
        // address as the operator changes the filter.
        model.addAttribute("filterQuery", CategoryFilter.of(status, feature, label, q).query());
        model.addAttribute("typeLabelKey", CategoryTypeLabels.labelKey(category.getType()));
        model.addAttribute("typeTone", CategoryTypeLabels.tone(category.getType()));
        model.addAttribute("pimNames", String.join(", ", pimCategoryOptions.namesOf(category.getPimCategoryIds())));
        model.addAttribute("categoryMarketplaceNames", category.getMarketplaceDefinitions().stream()
                .filter(definition -> definition.isEnabled() && definition.isComplete())
                .map(MarketplaceDefinition::getName)
                .map(marketplaces::displayName)
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList());
        model.addAttribute("settingsHref", CatalogPaths.categorySettings(catalogId, categoryId));
        model.addAttribute("basicsHref", CatalogPaths.categoryBasics(catalogId, categoryId));
        model.addAttribute("addHref", CatalogPaths.productsAdd(catalogId, categoryId));
        model.addAttribute("newProductHref", CatalogPaths.newProduct(catalogId, categoryId));
        model.addAttribute("bulkAction", CatalogPaths.productsBulk(catalogId, categoryId));
        model.addAttribute("backHref", CatalogPaths.catalog(catalogId));
        return "catalog/category";
    }

    @PostMapping("/dashboard/catalogs/{catalogId}/category/{categoryId}/products/bulk")
    public String bulk(@PathVariable String catalogId, @PathVariable String categoryId,
                       @RequestParam String action, @RequestParam(required = false) List<String> productIds,
                       @RequestParam(required = false) String status, @RequestParam(required = false) String feature,
                       @RequestParam(required = false) String label, @RequestParam(required = false) String q,
                       Locale locale, RedirectAttributes redirectAttributes) {
        ProductCatalog catalog = access.requireCatalog(storeId(), catalogId);
        CategoryDefinition category = access.requireCategory(catalog, categoryId);
        // An automatic category computes its list; whatever a hand-made POST names there is not the operator's to change.
        String refused = refuseAutomatic(category, catalogId, categoryId, locale, redirectAttributes);
        if (refused != null) {
            return refused;
        }
        // The form copies the page's address into itself; only the filter the page understands comes back.
        String back = "redirect:" + CatalogPaths.category(catalogId, categoryId) + CategoryFilter.of(status, feature, label, q).query();
        if (productIds == null || productIds.isEmpty()) {
            redirectAttributes.addFlashAttribute(CatalogsController.ERROR_FLASH,
                    messageSource.getMessage("catalog.products.bulk.none", null, locale));
            return back;
        }
        // Read by the category's own key, so an id smuggled in from another category simply finds nothing; such an
        // id (or one deleted in the meantime) is skipped and counted in the outcome, not passed over in silence.
        List<String> requested = productIds.stream().distinct().toList();
        List<Product> products = requested.stream()
                .map(productId -> productRepository.findByProductId(category.getCategoryId(), productId))
                .filter(Objects::nonNull)
                .toList();
        String messageKey = switch (action) {
            case "enable" -> "catalog.products.bulk.enabled";
            case "disable" -> "catalog.products.bulk.disabled";
            case "delete" -> "catalog.products.bulk.deleted";
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        };
        int done = "delete".equals(action) ? delete(products) : setEnabled(products, "enable".equals(action));
        int skipped = requested.size() - done;
        String message = skipped > 0
                ? messageSource.getMessage(messageKey + ".skipped", new Object[]{done, skipped}, locale)
                : messageSource.getMessage(messageKey, new Object[]{done}, locale);
        if (done == 0) {
            redirectAttributes.addFlashAttribute(CatalogsController.WARNING_FLASH, message);
        } else {
            SettingsFlash.onRedirect(redirectAttributes, message);
        }
        return back;
    }

    @GetMapping("/dashboard/catalogs/{catalogId}/category/{categoryId}/products/add")
    public String addProducts(@PathVariable String catalogId, @PathVariable String categoryId, Model model,
                              Locale locale, RedirectAttributes redirectAttributes) {
        ProductCatalog catalog = access.requireCatalog(storeId(), catalogId);
        CategoryDefinition category = access.requireCategory(catalog, categoryId);
        String refused = refuseAutomatic(category, catalogId, categoryId, locale, redirectAttributes);
        if (refused != null) {
            return refused;
        }
        // Without PIM categories the engine has nothing to match, and reading the inventory would be wasted work.
        List<RecommendationRow> rows = List.of();
        if (category.hasCategoryMapping()) {
            SupplierLabelMap labels = supplierLabels.forStoreId(storeId());
            rows = recommendationEngine.getRecommendationsNotInCategory(pimCatalog.withStoreData(storeId()), category, inventory.withEnabledSuppliersOnly(storeId())).stream()
                    .map(recommendation -> RecommendationRow.of(recommendation, catalogId, categoryId, labels::of))
                    .toList();
        }
        Map<String, Long> brandCounts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        rows.forEach(row -> brandCounts.merge(row.brand(), 1L, Long::sum));
        model.addAttribute("catalog", catalog);
        model.addAttribute("category", category);
        model.addAttribute("rows", rows);
        model.addAttribute("brandCounts", brandCounts);
        model.addAttribute("hasMapping", category.hasCategoryMapping());
        model.addAttribute("pimNames", String.join(", ", pimCategoryOptions.namesOf(category.getPimCategoryIds())));
        model.addAttribute("filtersCount", category.getInventoryDefinitions().size());
        model.addAttribute("filtersHref", CatalogPaths.categoryFilters(catalogId, categoryId));
        model.addAttribute("basicsHref", CatalogPaths.categoryBasics(catalogId, categoryId));
        model.addAttribute("reviewAction", CatalogPaths.productsAddReview(catalogId, categoryId));
        model.addAttribute("newProductHref", CatalogPaths.newProduct(catalogId, categoryId));
        model.addAttribute("backHref", CatalogPaths.category(catalogId, categoryId));
        return "catalog/products-add";
    }

    /**
     * The review and the save answer a POST; a reload, a bookmark or a history entry asks for them with a GET and gets
     * the products to choose from again instead of a 405.
     */
    @GetMapping({"/dashboard/catalogs/{catalogId}/category/{categoryId}/products/add/review",
            "/dashboard/catalogs/{catalogId}/category/{categoryId}/products/add/save"})
    public String reviewReloaded(@PathVariable String catalogId, @PathVariable String categoryId) {
        access.requireCategory(access.requireCatalog(storeId(), catalogId), categoryId);
        return "redirect:" + CatalogPaths.productsAdd(catalogId, categoryId);
    }

    @PostMapping("/dashboard/catalogs/{catalogId}/category/{categoryId}/products/add/review")
    public String reviewProducts(@PathVariable String catalogId, @PathVariable String categoryId,
                                 @RequestParam(required = false) List<String> eans,
                                 @RequestParam(required = false) String returnTo, Model model, Locale locale,
                                 RedirectAttributes redirectAttributes) {
        ProductCatalog catalog = access.requireCatalog(storeId(), catalogId);
        CategoryDefinition category = access.requireCategory(catalog, categoryId);
        String refused = refuseAutomatic(category, catalogId, categoryId, locale, redirectAttributes);
        if (refused != null) {
            return refused;
        }
        if (eans == null || eans.isEmpty()) {
            redirectAttributes.addFlashAttribute(CatalogsController.ERROR_FLASH,
                    messageSource.getMessage("catalog.products.review.none", null, locale));
            return "redirect:" + CatalogPaths.productsAdd(catalogId, categoryId);
        }
        ProductsAddReview.Prepared prepared = review.prepare(storeId(), category, eans, null);
        String view = review.render(catalog, category, prepared.form(), prepared.skipped(), prepared.skippedExisting(),
                Map.of(), model, locale);
        applyReturnTo(returnTo, model, prepared.skippedExisting().size());
        return view;
    }

    @PostMapping("/dashboard/catalogs/{catalogId}/category/{categoryId}/products/add/save")
    public String saveProducts(@PathVariable String catalogId, @PathVariable String categoryId,
                               @ModelAttribute ProductsBulkAddForm form,
                               @RequestParam(required = false) String returnTo,
                               @RequestParam(defaultValue = "0") int skippedBefore, Model model, Locale locale,
                               RedirectAttributes redirectAttributes, HttpServletResponse response) {
        ProductCatalog catalog = access.requireCatalog(storeId(), catalogId);
        CategoryDefinition category = access.requireCategory(catalog, categoryId);
        String refused = refuseAutomatic(category, catalogId, categoryId, locale, redirectAttributes);
        if (refused != null) {
            return refused;
        }
        Map<String, String> errors = form.validate(category.getGroupingOrder(), pricingGroups(category));
        if (!errors.isEmpty()) {
            response.setStatus(HttpStatus.UNPROCESSABLE_ENTITY.value());
            String view = review.render(catalog, category, form, List.of(), List.of(), errors, model, locale);
            applyReturnTo(returnTo, model, skippedBefore);
            return view;
        }
        int added = review.save(storeId(), category, form);
        // A review opened from the inventory before "Dodaj do katalogu" chose its category on the review page itself.
        Optional<String> backToInventory = InventoryReturnTo.safe(returnTo);
        if (backToInventory.isPresent()) {
            // The review already dropped what the category had then; only the inventory notice reports that number.
            int skipped = form.getProducts().size() - added + reviewSkipped(skippedBefore);
            review.noticeForInventory(redirectAttributes, catalogId, category, added, skipped, locale);
            return "redirect:" + backToInventory.get();
        }
        // Nothing saved is not a success: the category page shows it in its warning alert.
        if (added == 0) {
            redirectAttributes.addFlashAttribute(CatalogsController.WARNING_FLASH,
                    messageSource.getMessage("catalog.products.added.none", null, locale));
        } else {
            SettingsFlash.onRedirect(redirectAttributes,
                    messageSource.getMessage("catalog.products.added", new Object[]{added}, locale));
        }
        return "redirect:" + CatalogPaths.category(catalogId, categoryId);
    }

    @GetMapping("/dashboard/catalogs/{catalogId}/category/{categoryId}/products/new")
    public String newProduct(@PathVariable String catalogId, @PathVariable String categoryId,
                             @RequestParam(required = false) String ean,
                             @RequestParam(required = false) String status, @RequestParam(required = false) String feature,
                             @RequestParam(required = false) String label, @RequestParam(required = false) String q,
                             Model model, Locale locale, RedirectAttributes redirectAttributes) {
        ProductCatalog catalog = access.requireCatalog(storeId(), catalogId);
        CategoryDefinition category = access.requireCategory(catalog, categoryId);
        String refused = refuseAutomatic(category, catalogId, categoryId, locale, redirectAttributes);
        if (refused != null) {
            return refused;
        }
        Store store = storesRepository.findById(storeId());
        CategoryFilter currentFilter = CategoryFilter.of(status, feature, label, q);
        if (StringUtils.isBlank(ean)) {
            return renderProduct(catalog, category, store, null, ProductForm.forNewProduct(), null, Map.of(), null,
                    currentFilter, model, locale);
        }
        MatchedInventory matched = inventory.withEnabledSuppliersOnly(storeId()).findByEan(ean);
        // The link was followed from a list read earlier; a product can leave the inventory in the meantime, and that
        // is no reason to refuse the page — the form simply opens empty and says why.
        if (matched.isEmpty()) {
            return renderProduct(catalog, category, store, null, ProductForm.forNewProduct(), null, Map.of(),
                    messageSource.getMessage("catalog.products.new.eanNotInInventory", new Object[]{ean}, locale),
                    currentFilter, model, locale);
        }
        InventoryKey key = matched.getInventoryKey();
        Optional<PimEntry> entry = review.pimEntryOfGroup(storeId(), key);
        Product prefilled = new ProductRecommendation(category, matched, entry).toProduct();
        ProductForm form = ProductForm.from(prefilled);
        // Nothing is saved yet, so there is no identity to protect: the PIM entry is resolved again when it is.
        form.rememberSaved(null);
        return renderProduct(catalog, category, store, null, form, prefilled.getPimId(), Map.of(), null,
                currentFilter, model, locale);
    }

    @PostMapping("/dashboard/catalogs/{catalogId}/category/{categoryId}/products/new")
    public String createProduct(@PathVariable String catalogId, @PathVariable String categoryId,
                                @ModelAttribute ProductForm form,
                                @RequestParam(required = false) String status,
                                @RequestParam(required = false) String feature,
                                @RequestParam(required = false) String filterLabel, @RequestParam(required = false) String q,
                                @RequestHeader(value = SettingsPaths.ASYNC_HEADER, required = false) String requestedWith,
                                Model model, Locale locale, RedirectAttributes redirectAttributes,
                                HttpServletRequest request, HttpServletResponse response) {
        ProductCatalog catalog = access.requireCatalog(storeId(), catalogId);
        CategoryDefinition category = access.requireCategory(catalog, categoryId);
        String refused = refuseAutomatic(category, catalogId, categoryId, locale, redirectAttributes);
        if (refused != null) {
            return refused;
        }
        Store store = storesRepository.findById(storeId());
        boolean async = SettingsPaths.isAsync(requestedWith);
        // "label" is the product's own field in this form, so the label of the list travels as "filterLabel".
        CategoryFilter currentFilter = CategoryFilter.of(status, feature, filterLabel, q);
        form.rememberSaved(null);
        Map<String, String> errors = form.validate(category.getGroupingOrder(), pricingGroups(category),
                marketplaceNames(store));
        if (!errors.isEmpty()) {
            return rejected(renderProduct(catalog, category, store, null, form, null, errors, null, currentFilter,
                    model, locale), PRODUCT_FRAGMENT, async, response);
        }
        Product product = form.toNewProduct(category.getCategoryId());
        // The same form sent again (Back, a double click without JavaScript) finds the product it added the first time,
        // by the identifiers the review compares with: the category keeps one record, and the page says why not two.
        InventoryKey key = InventoryKey.fromProduct(product);
        if (productRepository.findAll(category.getCategoryId()).stream().map(InventoryKey::fromProduct).anyMatch(key::matches)) {
            return rejected(renderProduct(catalog, category, store, null, form, null, Map.of("ean", DUPLICATE), null,
                    currentFilter, model, locale), PRODUCT_FRAGMENT, async, response);
        }
        // Resolved the way the prefill and the review resolve it, through its inventory group: asked by its own EAN
        // alone, an entry held under a sibling EAN would be missed and the product saved without a pim id.
        review.pimEntryOf(storeId(), inventory.withEnabledSuppliersOnly(storeId()), product).ifPresent(entry -> {
            product.setPimId(entry.pimId());
            product.setBrand(brandMapper.unifyBrand(entry.brand()));
        });
        productRepository.save(product);
        pimEntryRequester.requestMissingEntry(storeId(), product);
        catalogPlacement.evict(storeId());
        return saved(CatalogPaths.category(catalogId, categoryId) + currentFilter.query(),
                messageSource.getMessage("product.added", new Object[]{product.getName()}, locale), async, model,
                redirectAttributes, request, response, PRODUCT_FRAGMENT,
                () -> renderProduct(catalog, category, store, null, form, product.getPimId(), Map.of(), null,
                        currentFilter, model, locale));
    }

    @GetMapping("/dashboard/catalogs/{catalogId}/category/{categoryId}/products/{productId}")
    public String product(@PathVariable String catalogId, @PathVariable String categoryId, @PathVariable String productId,
                          @RequestParam(required = false) String status, @RequestParam(required = false) String feature,
                          @RequestParam(required = false) String label, @RequestParam(required = false) String q,
                          Model model, Locale locale, RedirectAttributes redirectAttributes) {
        ProductCatalog catalog = access.requireCatalog(storeId(), catalogId);
        CategoryDefinition category = access.requireCategory(catalog, categoryId);
        // A missing product is a 404 regardless of the category's type; only once it is known to exist can the
        // category being automatic (nothing to edit there) redirect instead.
        Product product = access.requireProduct(category, productId);
        String refused = refuseAutomatic(category, catalogId, categoryId, locale, redirectAttributes);
        if (refused != null) {
            return refused;
        }
        return renderProduct(catalog, category, storesRepository.findById(storeId()), product, ProductForm.from(product),
                product.getPimId(), Map.of(), null, CategoryFilter.of(status, feature, label, q), model, locale);
    }

    @PostMapping("/dashboard/catalogs/{catalogId}/category/{categoryId}/products/{productId}")
    public String saveProduct(@PathVariable String catalogId, @PathVariable String categoryId, @PathVariable String productId,
                              @ModelAttribute ProductForm form,
                              @RequestParam(required = false) String status,
                              @RequestParam(required = false) String feature,
                              @RequestParam(required = false) String filterLabel, @RequestParam(required = false) String q,
                              @RequestHeader(value = SettingsPaths.ASYNC_HEADER, required = false) String requestedWith,
                              Model model, Locale locale, RedirectAttributes redirectAttributes,
                              HttpServletRequest request, HttpServletResponse response) {
        ProductCatalog catalog = access.requireCatalog(storeId(), catalogId);
        CategoryDefinition category = access.requireCategory(catalog, categoryId);
        Product product = access.requireProduct(category, productId);
        String refused = refuseAutomatic(category, catalogId, categoryId, locale, redirectAttributes);
        if (refused != null) {
            return refused;
        }
        Store store = storesRepository.findById(storeId());
        boolean async = SettingsPaths.isAsync(requestedWith);
        // "label" is the product's own field in this form, so the label of the list travels as "filterLabel".
        CategoryFilter currentFilter = CategoryFilter.of(status, feature, filterLabel, q);
        // Identity and brand belong to the saved product, not to the request: a forged PIM id would let the offer of
        // this product claim another entry.
        form.rememberSaved(product);
        Map<String, String> errors = form.validate(category.getGroupingOrder(), pricingGroups(category),
                marketplaceNames(store));
        if (!errors.isEmpty()) {
            return rejected(renderProduct(catalog, category, store, product, form, product.getPimId(), errors, null,
                    currentFilter, model, locale), PRODUCT_FRAGMENT, async, response);
        }
        // A pending product is looked up in the PIM on every save, the way an added one is: the EAN may have been
        // corrected just now, or the PIM may have created the entry since. A product the PIM knows keeps its entry.
        // Asked with the EAN as it will be saved, before anything of the form reaches the product.
        InventoryKey key = InventoryKey.fromEan(StringUtils.trimToNull(form.getEan()));
        Optional<PimEntry> joined = Optional.empty();
        if (!form.identifiersLocked()) {
            Product asSaved = new Product();
            asSaved.setEan(StringUtils.trimToNull(form.getEan()));
            joined = review.pimEntryOf(storeId(), inventory.withEnabledSuppliersOnly(storeId()), asSaved);
        }
        if (form.identifiersChanged() || joined.isPresent()) {
            // Corrected codes, or the entry they lead to, must not be another product's of the category: the category
            // would list it twice and the price list would price it twice.
            Set<String> joinedPimIds = joined.map(entry -> review.aliasesOf(storeId(), entry.pimId())).orElse(Set.of());
            boolean taken = productRepository.findAll(category.getCategoryId()).stream()
                    .filter(other -> !other.getProductId().equals(product.getProductId()))
                    .anyMatch(other -> key.matches(InventoryKey.fromProduct(other))
                            // a product without an entry holds none of its ids; the immutable set throws on null
                            || other.getPimId() != null && joinedPimIds.contains(other.getPimId()));
            if (taken) {
                return rejected(renderProduct(catalog, category, store, product, form, product.getPimId(),
                        Map.of("ean", DUPLICATE), null, currentFilter, model, locale), PRODUCT_FRAGMENT, async, response);
            }
        }
        form.applyTo(product);
        joined.ifPresent(entry -> {
            product.setPimId(entry.pimId());
            product.setBrand(brandMapper.unifyBrand(entry.brand()));
        });
        try {
            productRepository.save(product);
        } catch (ConditionalCheckFailedException e) {
            // Another save of this product (another tab, a bulk action) got there first. No version travels with the
            // form (ruling D-M15/OD-7), so this is the version read a moment ago losing the race, answered at the form.
            response.setStatus(HttpStatus.UNPROCESSABLE_ENTITY.value());
            String view = renderProduct(catalog, category, store, product, form, product.getPimId(),
                    Map.of(PRODUCT_FORM, "product.conflict"), null, currentFilter, model, locale);
            return async ? PRODUCT_FRAGMENT : view;
        }
        pimEntryRequester.requestMissingEntry(storeId(), product);
        // An edit may change the codes the inventory's "W katalogu" compares.
        catalogPlacement.evict(storeId());
        return saved(CatalogPaths.category(catalogId, categoryId) + currentFilter.query(),
                messageSource.getMessage(joined.isPresent() ? "product.saved.pimAttached" : "product.saved",
                        new Object[]{product.getName()}, locale), async, model,
                redirectAttributes, request, response, PRODUCT_FRAGMENT,
                () -> renderProduct(catalog, category, store, product, form, product.getPimId(), Map.of(), null,
                        currentFilter, model, locale));
    }

    /**
     * Links the product to the PIM entry whose id was typed. A form of its own, beside the product form: the id is
     * never taken from a save of the product, and sending the id the product already has takes the entry's codes again.
     */
    @PostMapping("/dashboard/catalogs/{catalogId}/category/{categoryId}/products/{productId}/pim")
    public String linkPimEntry(@PathVariable String catalogId, @PathVariable String categoryId,
                               @PathVariable String productId,
                               @RequestParam(required = false) String pimId,
                               @RequestParam(required = false) String status,
                               @RequestParam(required = false) String feature,
                               @RequestParam(required = false) String filterLabel, @RequestParam(required = false) String q,
                               @RequestHeader(value = SettingsPaths.ASYNC_HEADER, required = false) String requestedWith,
                               Model model, Locale locale, RedirectAttributes redirectAttributes,
                               HttpServletRequest request, HttpServletResponse response) {
        ProductCatalog catalog = access.requireCatalog(storeId(), catalogId);
        CategoryDefinition category = access.requireCategory(catalog, categoryId);
        Product product = access.requireProduct(category, productId);
        String refused = refuseAutomatic(category, catalogId, categoryId, locale, redirectAttributes);
        if (refused != null) {
            return refused;
        }
        boolean async = SettingsPaths.isAsync(requestedWith);
        CategoryFilter currentFilter = CategoryFilter.of(status, feature, filterLabel, q);
        // What the page shows if the link is refused: the product as saved, read before the link may change it.
        ProductForm form = ProductForm.from(product);
        String savedPimId = product.getPimId();
        String error;
        ProductPimLink.Outcome outcome = null;
        try {
            outcome = pimLink.link(storeId(), product, pimId);
            error = outcome.error();
        } catch (ConditionalCheckFailedException e) {
            // Another save of this product got there first; nothing was written.
            error = "product.conflict";
        }
        if (error != null) {
            // As the product form answers: a refused value is 422 only for the script (the page is drawn again as
            // 200 without it), a lost race always.
            if (async || outcome == null) {
                response.setStatus(HttpStatus.UNPROCESSABLE_ENTITY.value());
            }
            product.setPimId(savedPimId);
            String view = renderProduct(catalog, category, storesRepository.findById(storeId()), product, form,
                    savedPimId, Map.of(), null, currentFilter, model, locale);
            model.addAttribute("pimLink", pimLinkView(catalogId, categoryId, product, pimId, error));
            return async ? PIM_LINK_FRAGMENT : view;
        }
        catalogPlacement.evict(storeId());
        return pimLinkChanged(catalog, category, product, currentFilter,
                messageSource.getMessage(outcome.changed() ? "product.pim.linked" : "product.pim.unchanged",
                        new Object[]{product.getName(), outcome.entry().name()}, locale),
                async, model, locale, redirectAttributes, request, response);
    }

    /** Unlinks the product: its codes stay and become editable, and a later save looks the PIM up by its EAN again. */
    @PostMapping("/dashboard/catalogs/{catalogId}/category/{categoryId}/products/{productId}/pim/detach")
    public String detachPimEntry(@PathVariable String catalogId, @PathVariable String categoryId,
                                 @PathVariable String productId,
                                 @RequestParam(required = false) String status,
                                 @RequestParam(required = false) String feature,
                                 @RequestParam(required = false) String filterLabel, @RequestParam(required = false) String q,
                                 @RequestHeader(value = SettingsPaths.ASYNC_HEADER, required = false) String requestedWith,
                                 Model model, Locale locale, RedirectAttributes redirectAttributes,
                                 HttpServletRequest request, HttpServletResponse response) {
        ProductCatalog catalog = access.requireCatalog(storeId(), catalogId);
        CategoryDefinition category = access.requireCategory(catalog, categoryId);
        Product product = access.requireProduct(category, productId);
        String refused = refuseAutomatic(category, catalogId, categoryId, locale, redirectAttributes);
        if (refused != null) {
            return refused;
        }
        boolean async = SettingsPaths.isAsync(requestedWith);
        CategoryFilter currentFilter = CategoryFilter.of(status, feature, filterLabel, q);
        String savedPimId = product.getPimId();
        try {
            pimLink.detach(product);
        } catch (ConditionalCheckFailedException e) {
            // Another save of this product got there first; nothing was written, so the page keeps the link.
            product.setPimId(savedPimId);
            response.setStatus(HttpStatus.UNPROCESSABLE_ENTITY.value());
            String view = renderProduct(catalog, category, storesRepository.findById(storeId()), product,
                    ProductForm.from(product), product.getPimId(), Map.of(), null, currentFilter, model, locale);
            model.addAttribute("pimLink", pimLinkView(catalogId, categoryId, product, null, "product.conflict"));
            return async ? PIM_LINK_FRAGMENT : view;
        }
        catalogPlacement.evict(storeId());
        return pimLinkChanged(catalog, category, product, currentFilter,
                messageSource.getMessage("product.pim.detached", new Object[]{product.getName()}, locale),
                async, model, locale, redirectAttributes, request, response);
    }

    // Back to the product page, not the list: the merchant sees the codes the product took, or edits the freed ones.
    private String pimLinkChanged(ProductCatalog catalog, CategoryDefinition category, Product product,
                                  CategoryFilter filter, String message, boolean async, Model model, Locale locale,
                                  RedirectAttributes redirectAttributes, HttpServletRequest request,
                                  HttpServletResponse response) {
        String nextPath = CatalogPaths.product(catalog.getCatalogId(), category.getCategoryId(), product.getProductId())
                + filter.query();
        return saved(nextPath, message, async, model, redirectAttributes, request, response, PIM_LINK_FRAGMENT,
                () -> renderProduct(catalog, category, storesRepository.findById(storeId()), product,
                        ProductForm.from(product), product.getPimId(), Map.of(), null, filter, model, locale));
    }

    /**
     * The "PIM link" card of a product page.
     *
     * @param entryName    the name of the linked entry; null without a link or when the index copy does not know it
     * @param entryKnown   false for a product whose pim id the index copy does not resolve (a deleted entry, or one
     *                     newer than this instance's copy)
     * @param typedPimId   what the field shows: the refused id as typed, else the product's own
     */
    public record PimLinkView(String pimId, String entryName, boolean entryKnown, String typedPimId, String error,
                              String linkAction, String detachAction) {
    }

    private PimLinkView pimLinkView(String catalogId, String categoryId, Product product, String typedPimId,
                                    String error) {
        String pimId = StringUtils.trimToNull(product.getPimId());
        Optional<PimEntry> entry = pimId == null ? Optional.empty() : pimLink.entryOf(storeId(), pimId);
        return new PimLinkView(pimId, entry.map(PimEntry::name).orElse(null), pimId == null || entry.isPresent(),
                error != null ? StringUtils.defaultString(typedPimId) : StringUtils.defaultString(pimId), error,
                CatalogPaths.productPim(catalogId, categoryId, product.getProductId()),
                CatalogPaths.productPimDetach(catalogId, categoryId, product.getProductId()));
    }

    @GetMapping("/dashboard/catalogs/{catalogId}/category/{categoryId}/products/{productId}/delete")
    public String confirmDeleteProduct(@PathVariable String catalogId, @PathVariable String categoryId,
                                       @PathVariable String productId, Model model, Locale locale,
                                       RedirectAttributes redirectAttributes) {
        ProductCatalog catalog = access.requireCatalog(storeId(), catalogId);
        CategoryDefinition category = access.requireCategory(catalog, categoryId);
        Product product = access.requireProduct(category, productId);
        String refused = refuseAutomatic(category, catalogId, categoryId, locale, redirectAttributes);
        if (refused != null) {
            return refused;
        }
        model.addAttribute("confirm", new ConfirmAction(
                messageSource.getMessage("product.delete.title", new Object[]{product.getName()}, locale),
                messageSource.getMessage("product.delete.message", null, locale),
                messageSource.getMessage("product.delete", null, locale),
                CatalogPaths.productDelete(catalogId, categoryId, productId),
                CatalogPaths.product(catalogId, categoryId, productId)));
        model.addAttribute("backLabel", product.getName());
        return "settings-confirm";
    }

    @PostMapping("/dashboard/catalogs/{catalogId}/category/{categoryId}/products/{productId}/delete")
    public String deleteProduct(@PathVariable String catalogId, @PathVariable String categoryId,
                                @PathVariable String productId, Locale locale, RedirectAttributes redirectAttributes) {
        ProductCatalog catalog = access.requireCatalog(storeId(), catalogId);
        CategoryDefinition category = access.requireCategory(catalog, categoryId);
        Product product = access.requireProduct(category, productId);
        String refused = refuseAutomatic(category, catalogId, categoryId, locale, redirectAttributes);
        if (refused != null) {
            return refused;
        }
        // Deleted whatever its version: a save of the product landing after this page read it does not fail the delete.
        productRepository.deleteWhateverItsVersion(product);
        catalogPlacement.evict(storeId());
        SettingsFlash.onRedirect(redirectAttributes,
                messageSource.getMessage("product.deleted", new Object[]{product.getName()}, locale));
        return "redirect:" + CatalogPaths.category(catalogId, categoryId);
    }

    private static List<String> marketplaceNames(Store store) {
        return store.getMarketplaces().stream().map(MarketplaceIntegration::getName).toList();
    }

    /**
     * @param existing     the saved product, or null for one being created
     * @param pimId        the entry the product resolves to, or null when it has none; never taken from the form
     * @param notice       a sentence about how the form was filled (an EAN the inventory no longer has), or null
     * @param filter       the filter the category page was showing when this page was reached, carried through the
     *                     form so the redirect after a save (and the way back) returns to the same list
     */
    private String renderProduct(ProductCatalog catalog, CategoryDefinition category, Store store, Product existing,
                                 ProductForm form, String pimId, Map<String, String> errors, String notice,
                                 CategoryFilter filter, Model model, Locale locale) {
        boolean edit = existing != null;
        String catalogId = catalog.getCatalogId();
        String categoryId = category.getCategoryId();
        model.addAttribute("form", form);
        model.addAttribute("errors", errors);
        model.addAttribute("existing", edit);
        model.addAttribute("catalog", catalog);
        model.addAttribute("category", category);
        model.addAttribute("prefillNotice", notice);
        model.addAttribute("filter", filter);
        model.addAttribute("labels", category.getGroupingOrder());
        model.addAttribute("pricingGroups", pricingGroups(category));
        model.addAttribute("availabilityTypes", Arrays.stream(ProductAvailabilityType.values()).map(Enum::name).toList());
        model.addAttribute("storeMarketplaces", store.getMarketplaces().stream()
                .map(integration -> Map.of("name", integration.getName(),
                        "displayName", marketplaces.displayName(integration.getName())))
                .toList());
        model.addAttribute("formAction", edit
                ? CatalogPaths.product(catalogId, categoryId, existing.getProductId())
                : CatalogPaths.newProduct(catalogId, categoryId));
        model.addAttribute("backHref", CatalogPaths.category(catalogId, categoryId) + filter.query());
        model.addAttribute("pageTitle", edit
                ? existing.getName() : messageSource.getMessage("product.page.new", null, locale));
        model.addAttribute("deleteHref", edit
                ? CatalogPaths.productDelete(catalogId, categoryId, existing.getProductId()) : null);
        model.addAttribute("productId", edit ? existing.getProductId() : null);
        model.addAttribute("pimLink", edit ? pimLinkView(catalogId, categoryId, existing, null, null) : null);
        model.addAttribute("leadParts", lead(form, pimId, locale));
        // Rarely used sections open by themselves when they hold something, and whenever they hold a mistake to fix.
        model.addAttribute("openStock", form.hasStockOrMarketplaceValues()
                || errors.containsKey("stockExpectedQty") || errors.containsKey("restockPricePromo")
                || errors.containsKey("restockPriceStandard") || errors.containsKey("marketplaces"));
        model.addAttribute("openClient", form.hasClientData() || errors.keySet().stream()
                .anyMatch(field -> field.startsWith(ProductForm.ATTRIBUTE) || field.startsWith(ProductForm.FILTER)
                        || field.startsWith(ProductForm.METADATA)));
        return PRODUCT_VIEW;
    }

    /** One part of the line under the product title; {@code warn} shows it as a warning pill. */
    public record LeadPart(String text, boolean warn) {
    }

    /**
     * What the product is, in one line: its identifiers, its PIM entry (or that it has none) and its brand. Plain text
     * parts; the template escapes them and draws the missing entry as a pill.
     */
    private List<LeadPart> lead(ProductForm form, String pimId, Locale locale) {
        List<LeadPart> parts = new ArrayList<>();
        if (StringUtils.isNotBlank(form.getEan())) {
            parts.add(new LeadPart("EAN " + form.getEan(), false));
        }
        if (StringUtils.isNotBlank(form.getManufacturerCode())) {
            parts.add(new LeadPart(form.getManufacturerCode(), false));
        }
        parts.add(StringUtils.isNotBlank(pimId)
                ? new LeadPart("PIM " + pimId, false)
                : new LeadPart(messageSource.getMessage("catalog.products.add.noPimEntry", null, locale), true));
        if (StringUtils.isNotBlank(form.getBrand())) {
            parts.add(new LeadPart(form.getBrand(), false));
        }
        return parts;
    }

    private String rejected(String view, String fragment, boolean async, HttpServletResponse response) {
        if (async) {
            response.setStatus(HttpStatus.UNPROCESSABLE_ENTITY.value());
            return fragment;
        }
        return view;
    }

    /** Success: with JavaScript the form answers 200 + data-cl-redirect and the script navigates; otherwise a PRG redirect. */
    private String saved(String nextPath, String message, boolean async, Model model, RedirectAttributes redirectAttributes,
                         HttpServletRequest request, HttpServletResponse response, String fragment, Supplier<String> rerender) {
        if (async) {
            SettingsFlash.forNextPage(request, response, nextPath, message);
            rerender.get();
            model.addAttribute("redirectTo", nextPath);
            return fragment;
        }
        SettingsFlash.onRedirect(redirectAttributes, message);
        return "redirect:" + nextPath;
    }

    /** A review opened from the inventory list goes back there: "Back", "Cancel" and the redirect after saving. */
    private static void applyReturnTo(String returnTo, Model model, int skippedBefore) {
        InventoryReturnTo.safe(returnTo).ifPresent(target -> {
            model.addAttribute("backHref", target);
            model.addAttribute("returnTo", target);
            model.addAttribute("skippedBefore", reviewSkipped(skippedBefore));
        });
    }

    /** Sent back by the review form, so a forged value only changes the text of the notice; kept within the review limit. */
    private static int reviewSkipped(int skippedBefore) {
        return Math.clamp(skippedBefore, 0, MAX_ADDED_PRODUCTS);
    }

    /**
     * Products are kept by hand in a manual category only: an automatic one computes its list from the inventory, so a
     * saved product would show up neither there nor among the proposals, and there is nothing to edit or delete.
     */
    private String refuseAutomatic(CategoryDefinition category, String catalogId, String categoryId, Locale locale,
                                   RedirectAttributes redirectAttributes) {
        if (!category.hasType(CategoryDefinitionType.Dynamic)) {
            return null;
        }
        redirectAttributes.addFlashAttribute(CatalogsController.ERROR_FLASH,
                messageSource.getMessage("catalog.products.add.dynamic", null, locale));
        return "redirect:" + CatalogPaths.category(catalogId, categoryId);
    }

    private static List<String> pricingGroups(CategoryDefinition category) {
        return ProductsAddReview.pricingGroups(category);
    }

    private List<ProductRow> rowsOf(ProductCatalog catalog, CategoryDefinition category) {
        if (category.hasType(CategoryDefinitionType.Dynamic)) {
            // Without PIM categories the engine has nothing to match, and reading the inventory would be wasted work.
            // The engine answers in its own order (brand, then price); both kinds of category read the same way.
            return category.hasCategoryMapping()
                    ? recommendationEngine.getRecommendations(pimCatalog.withStoreData(storeId()), category, inventory.withEnabledSuppliersOnly(storeId())).stream()
                            .sorted(byLabelThenName(ProductRecommendation::getLabel, ProductRecommendation::getName))
                            .map(recommendation -> ProductRow.ofRecommendation(recommendation, category))
                            .toList()
                    : List.of();
        }
        Set<String> connected = marketplaceNames(storesRepository.findById(storeId())).stream()
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        return productRepository.findAll(category.getCategoryId()).stream()
                .sorted(byLabelThenName(Product::getLabel, Product::getName))
                .map(product -> ProductRow.of(product, category, catalog.getCatalogId(), marketplaces::displayName, connected))
                .toList();
    }

    /** The order of every product list: by label, then by name, regardless of case; a missing value goes last. */
    private static <T> Comparator<T> byLabelThenName(Function<T, String> label, Function<T, String> name) {
        return Comparator.comparing(label, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                .thenComparing(name, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER));
    }

    /**
     * Switches every product on or off and says how many were switched. The switch is one field, so a product another
     * save changed in the meantime is read again and switched on that fresh copy (the other save is kept); the first
     * attempt uses the product already read above, so an undisturbed switch costs no second read. A product deleted
     * in the meantime, or one that keeps changing until the retries run out, is not switched and is counted with the
     * skipped ones -- the request never fails for it.
     *
     * <p>Nothing is thrown from inside the executor: its Spring Retry proxy recovers ConditionalCheckFailedException
     * only, and would hand any other exception out as an ExhaustedRetryException. A product found gone is reported
     * through a flag instead, and the saver leaves it alone.
     */
    private int setEnabled(List<Product> products, boolean enabled) {
        int switched = 0;
        for (Product product : products) {
            AtomicReference<Product> alreadyRead = new AtomicReference<>(product);
            AtomicBoolean gone = new AtomicBoolean();
            try {
                optimisticLockingExecutor.modifyAndSave(
                        () -> Optional.ofNullable(alreadyRead.getAndSet(null))
                                .orElseGet(() -> productRepository.findByProductId(product.getCategoryId(), product.getProductId())),
                        current -> {
                            gone.set(current == null);
                            if (current != null) {
                                current.setEnabled(enabled);
                            }
                        },
                        current -> {
                            if (current != null) {
                                productRepository.save(current);
                            }
                        });
            } catch (OptimisticLockingExhaustedException e) {
                continue;
            }
            if (!gone.get()) {
                switched++;
            }
        }
        return switched;
    }

    /** What the operator chose goes, even when it was saved meanwhile: the delete does not ask for the version it read. */
    private int delete(List<Product> products) {
        products.forEach(productRepository::deleteWhateverItsVersion);
        catalogPlacement.evict(storeId());
        return products.size();
    }

    private static String storeId() {
        return CustomSecurityContext.getStoreId();
    }
}
