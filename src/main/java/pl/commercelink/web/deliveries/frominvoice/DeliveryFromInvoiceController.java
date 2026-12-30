package pl.commercelink.web.deliveries.frominvoice;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriComponentsBuilder;
import pl.commercelink.externaloffers.OfferEans;
import pl.commercelink.inventory.deliveries.Delivery;
import pl.commercelink.inventory.deliveries.DeliveryTaxResolver;
import pl.commercelink.inventory.deliveries.InvoiceDeliveryRequest;
import pl.commercelink.inventory.deliveries.InvoiceDeliveryService;
import pl.commercelink.inventory.supplier.SupplierChoice;
import pl.commercelink.inventory.supplier.SupplierLabels;
import pl.commercelink.invoicing.api.BillingParty;
import pl.commercelink.invoicing.api.Invoice;
import pl.commercelink.invoicing.api.InvoicePosition;
import pl.commercelink.invoicing.api.Price;
import pl.commercelink.products.ProductCatalogRepository;
import pl.commercelink.products.ProductData;
import pl.commercelink.products.ProductDataResolver;
import pl.commercelink.starter.security.CustomSecurityContext;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;
import pl.commercelink.web.orders.Money;
import pl.commercelink.web.orders.OrderFlash;
import pl.commercelink.web.orders.OrderFormats;
import pl.commercelink.web.orders.OrderPageModelFactory;

import jakarta.servlet.http.HttpServletResponse;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.isNotBlank;
import static org.apache.commons.lang3.StringUtils.trimToNull;

/**
 * "Utwórz dostawę z faktury" (store ADMIN, needs an invoicing system): step 1 finds the supplier's pro-forma by its id
 * in the invoicing system or by the supplier order number; the panel then asks for the supplier (suggested when the
 * invoice's seller is exactly one of the store's) and, line by line, what the line is (a product, the shipping or
 * payment cost, or nothing) and saves a delivery ordered outside the system with the invoice as its pro-forma. The
 * invoice is read again on every request; nothing of it is stored before the save.
 */
@Slf4j
@Controller
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN') and !hasRole('SUPER_ADMIN')")
public class DeliveryFromInvoiceController {

    static final String START = "/dashboard/deliveries/from-invoice";
    static final String LINES = START + "/lines";
    private static final String BY_NUMBER = "number";
    private static final String BY_ID = "id";
    private static final String START_VIEW = "deliveries/from-invoice/start";
    private static final String LINES_VIEW = "deliveries/from-invoice/lines";
    private static final String P = "deliveries.fromInvoice.";
    private static final double HALF_A_CENT = 0.005;

    private final InvoiceDeliveryService invoiceDeliveries;
    private final StoresRepository storesRepository;
    private final SupplierChoice supplierChoice;
    private final SupplierLabels supplierLabels;
    private final DeliveryTaxResolver taxResolver;
    private final ProductDataResolver productDataResolver;
    private final ProductCatalogRepository productCatalogRepository;
    private final MessageSource messageSource;
    private final ObjectMapper objectMapper;

    @InitBinder
    void allowLongInvoices(WebDataBinder binder) {
        // Spring stops growing a list at 256 elements, and an invoice may be longer
        binder.setAutoGrowCollectionLimit(2000);
    }

    @GetMapping(START)
    public String start(@RequestParam(value = "ref", required = false) String ref,
                        @RequestParam(value = "by", required = false) String by,
                        Model model, Locale locale) {
        String storeId = storeId();
        String mode = BY_ID.equals(by) ? BY_ID : BY_NUMBER;
        List<InvoiceStartPage.Candidate> candidates = new ArrayList<>();
        Map<String, String> errors = new LinkedHashMap<>();
        boolean connected = invoiceDeliveries.isAvailable(storeId);

        if (connected && ref != null) {
            if (isBlank(ref)) {
                errors.put("ref", message(P + "start.error.ref", locale));
            } else {
                try {
                    List<Invoice> found = BY_ID.equals(mode)
                            ? invoiceDeliveries.findInvoice(storeId, ref).map(List::of).orElse(List.of())
                            : invoiceDeliveries.findInvoicesByOrderNumber(storeId, ref);
                    if (found.size() == 1) {
                        return "redirect:" + linesHref(found.getFirst().id());
                    }
                    if (found.isEmpty()) {
                        errors.put("ref", message(P + (BY_ID.equals(mode) ? "start.error.notFound.id" : "start.error.notFound.number"), locale));
                    }
                    for (Invoice invoice : found) {
                        candidates.add(new InvoiceStartPage.Candidate(invoice.id(), invoice.number(), sellerName(invoice.seller()), grossOf(invoice)));
                    }
                } catch (RuntimeException e) {
                    log.error("Invoicing system did not return the purchase invoice: store={} by={}", storeId, mode, e);
                    errors.put("ref", message(P + "start.error.unavailable", locale));
                }
            }
        }

        model.addAttribute("page", new InvoiceStartPage(connected, mode, ref, candidates));
        model.addAttribute("errors", errors);
        return START_VIEW;
    }

    @GetMapping(LINES)
    public String lines(@RequestParam("invoiceId") String invoiceId, Model model, RedirectAttributes flash,
                        Locale locale) {
        String storeId = storeId();
        Opened opened = open(storeId, invoiceId, flash, locale);
        if (opened.redirect() != null) {
            return opened.redirect();
        }
        Invoice invoice = opened.invoice();
        InvoiceDeliveryForm form = new InvoiceDeliveryForm();
        // several numbers on one invoice: which one this delivery is, only the operator knows
        if (isNotBlank(invoice.orderId()) && !invoice.orderId().contains(",")) {
            form.setExternalDeliveryId(invoice.orderId().trim());
        }
        String suggested = invoiceDeliveries.suggestedSupplier(storeId, invoice).orElse(null);
        form.setSupplier(suggested);
        form.setTax(taxOf(suggested));
        form.setPaymentTerms(String.valueOf(invoice.paymentToDate() == null ? 0
                : Math.max(0, ChronoUnit.DAYS.between(LocalDate.now(), invoice.paymentToDate()))));
        for (InvoicePosition position : positions(invoice)) {
            InvoiceDeliveryForm.Line line = new InvoiceDeliveryForm.Line();
            line.setQty(String.valueOf(position.qty()));
            line.setUnitCost(Money.inputRounded(netOf(position)));
            form.getLines().add(line);
        }
        addPage(model, storeId, invoice, form, suggested, suggested != null, sameNumber(storeId, suggested, form), null);
        return LINES_VIEW;
    }

    @PostMapping(LINES)
    public String save(@RequestParam("invoiceId") String invoiceId,
                       @ModelAttribute("form") InvoiceDeliveryForm form, Model model, RedirectAttributes flash,
                       HttpServletResponse response, Locale locale) {
        String storeId = storeId();
        Opened opened = open(storeId, invoiceId, flash, locale);
        if (opened.redirect() != null) {
            return opened.redirect();
        }
        Invoice invoice = opened.invoice();
        SupplierChoice.Resolution supplier = supplierChoice.resolve(store(storeId), form.getSupplier(), form.getCustomSupplier());
        List<InvoicePosition> positions = positions(invoice);
        if (form.getLines().size() != positions.size()) {
            // the invoice was edited in the invoicing system while the panel was open: its lines are no longer these
            OrderFlash.warning(flash, message(P + "error.invoiceChanged", locale));
            return "redirect:" + linesHref(invoiceId);
        }
        completeProducts(storeId, form, positions);
        Delivery sameNumber = sameNumber(storeId, supplier.accepted() ? supplier.identity() : null, form);
        InvoiceDeliveryForm.Errors errors = form.validate(supplier, sameNumber == null ? null : sameNumber.getDeliveryId());
        if (!errors.isEmpty()) {
            response.setStatus(HttpStatus.UNPROCESSABLE_ENTITY.value());
            addPage(model, storeId, invoice, form, supplier.identity(), false, sameNumber, errors);
            return LINES_VIEW;
        }
        String deliveryId = invoiceDeliveries.create(storeId, new InvoiceDeliveryRequest(supplier.identity(),
                form.getExternalDeliveryId().trim(), form.deliveryDate(), form.taxValue(), form.paymentTermsValue(),
                form.totalOf(InvoiceLineRole.SHIPPING), form.totalOf(InvoiceLineRole.PAYMENT), form.products(), invoice));
        OrderFlash.saved(flash, messageSource.getMessage(P + "created", new Object[]{invoice.number()}, locale));
        return "redirect:" + detailsHref(deliveryId);
    }

    @GetMapping(START + "/product")
    @ResponseBody
    public ProductLookup product(@RequestParam("ean") String typed) {
        String ean = OfferEans.unifyValid(typed);
        if (ean == null) {
            return new ProductLookup(null, null, null, false);
        }
        return productDataResolver.ofEan(storeId(), ean)
                .map(data -> new ProductLookup(ean, data.mfn(), data.name(), true))
                .orElse(new ProductLookup(ean, null, null, false));
    }

    /**
     * What depends on the supplier chosen in the panel: the pieces waiting for orders at it and the VAT multiplier a
     * delivery from it starts with. A choice the store cannot use answers as no supplier; the save reports it.
     */
    @GetMapping(START + "/supplier")
    @ResponseBody
    public SupplierHints supplier(@RequestParam(value = "supplier", required = false) String supplier,
                                  @RequestParam(value = "customSupplier", required = false) String customSupplier) {
        String storeId = storeId();
        String identity = supplierChoice.resolve(store(storeId), supplier, customSupplier).identity();
        return new SupplierHints(waitingAt(storeId, identity), taxOf(identity));
    }

    private record Opened(String redirect, Invoice invoice) {
    }

    /** The invoice of the address, or where to go instead (no invoicing system, gone, already on a delivery). */
    private Opened open(String storeId, String invoiceId, RedirectAttributes flash, Locale locale) {
        if (!invoiceDeliveries.isAvailable(storeId)) {
            return new Opened("redirect:" + START, null);
        }
        Optional<String> existing = invoiceDeliveries.deliveryHolding(storeId, invoiceId);
        if (existing.isPresent()) {
            OrderFlash.warning(flash, message(P + "alreadyCreated", locale));
            return new Opened("redirect:" + detailsHref(existing.get()), null);
        }
        Invoice invoice;
        try {
            invoice = invoiceDeliveries.findInvoice(storeId, invoiceId).orElse(null);
        } catch (RuntimeException e) {
            log.error("Invoicing system did not return the purchase invoice: store={} invoice={}", storeId, invoiceId, e);
            OrderFlash.warning(flash, message(P + "start.error.unavailable", locale));
            return new Opened("redirect:" + START, null);
        }
        if (invoice == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return new Opened(null, invoice);
    }

    /**
     * The supplier's delivery that already has the order number of the form. One order may come in two parts, so it does
     * not stop the save: the operator says that this one is separate.
     */
    private Delivery sameNumber(String storeId, String supplier, InvoiceDeliveryForm form) {
        return supplier == null || isBlank(form.getExternalDeliveryId()) ? null
                : invoiceDeliveries.deliveryWithOrderNumber(storeId, supplier, form.getExternalDeliveryId().trim()).orElse(null);
    }

    /**
     * A product line with a known EAN gets the manufacturer code the operator left empty; a typed code is kept, since
     * the supplier's own code is what the goods arrive under. The name falls back to the invoice line's.
     */
    private void completeProducts(String storeId, InvoiceDeliveryForm form, List<InvoicePosition> positions) {
        for (int i = 0; i < form.getLines().size(); i++) {
            InvoiceDeliveryForm.Line line = form.getLines().get(i);
            String ean = OfferEans.unifyValid(line.getEan());
            if (line.roleOrNull() != InvoiceLineRole.PRODUCT || ean == null) {
                continue;
            }
            Optional<ProductData> known = isBlank(line.getMfn()) || isBlank(line.getName())
                    ? productDataResolver.ofEan(storeId, ean) : Optional.empty();
            if (isBlank(line.getMfn())) {
                line.setMfn(known.map(ProductData::mfn).orElse(null));
            }
            if (isBlank(line.getName())) {
                line.setName(known.map(ProductData::name).filter(name -> !isBlank(name)).orElse(positions.get(i).name()));
            }
        }
    }

    private void addPage(Model model, String storeId, Invoice invoice, InvoiceDeliveryForm form, String supplier,
                         boolean supplierSuggested, Delivery sameNumber, InvoiceDeliveryForm.Errors errors) {
        List<InvoiceDeliveryPage.InvoiceLine> lines = new ArrayList<>();
        List<InvoicePosition> positions = positions(invoice);
        for (int i = 0; i < positions.size(); i++) {
            InvoicePosition position = positions.get(i);
            lines.add(new InvoiceDeliveryPage.InvoiceLine(i + 1, position.name(), position.qty(),
                    Money.format(netOf(position))));
        }
        String currency = lineCurrency(positions);
        String foreignCurrency = foreignCurrencyOf(invoice, currency);
        model.addAttribute("page", new InvoiceDeliveryPage(invoice.id(), invoice.number(),
                OrderPageModelFactory.safeWebUrl(invoice.viewUrl()), sellerName(invoice.seller()),
                supplierLabels.forStoreId(storeId).options(), supplierSuggested, taxOf(supplier), lines,
                linesHref(invoice.id()), START, json(waitingAt(storeId, supplier)),
                currency, foreignCurrency,
                sameNumber == null ? null : new InvoiceDeliveryPage.SameNumber(sameNumber.getDeliveryId(),
                        sameNumber.getShortenedDeliveryId(), OrderFormats.date(sameNumber.getOrderedAt()),
                        detailsHref(sameNumber.getDeliveryId())), totalOf(invoice, foreignCurrency)));
        model.addAttribute("form", form);
        model.addAttribute("supplierErrorField", errors == null ? null : errors.supplierField());
        model.addAttribute("errors", errors == null ? Map.of() : errors.messages());
        model.addAttribute("errorArguments", errors == null ? Map.of() : errors.arguments());
        model.addAttribute("catalogs", productCatalogRepository.findAll(storeId));
    }

    private Map<String, Integer> waitingAt(String storeId, String supplier) {
        return supplier == null ? Map.of() : invoiceDeliveries.waitingForOrders(storeId, supplier);
    }

    private String taxOf(String supplier) {
        return String.valueOf(supplier == null ? Price.DEFAULT_VAT_RATE : taxResolver.resolveFor(supplier));
    }

    private static List<InvoicePosition> positions(Invoice invoice) {
        return invoice.positions() == null ? List.of() : invoice.positions();
    }

    /**
     * The invoicing adapters convert every line with the invoice's rate, so on an invoice in EUR the lines are already
     * in złoty and are saved as they are; converting them again would count the rate twice.
     */
    private static String lineCurrency(List<InvoicePosition> positions) {
        return positions.stream().map(InvoicePosition::price).filter(price -> price != null && isNotBlank(price.currency()))
                .map(price -> price.currency().trim()).findFirst().orElse(Price.DEFAULT_CURRENCY);
    }

    private static String foreignCurrencyOf(Invoice invoice, String lineCurrency) {
        return isBlank(invoice.currency()) || invoice.currency().trim().equalsIgnoreCase(lineCurrency)
                ? null : invoice.currency().trim();
    }

    /** Unlike the lines, the total of an invoice in a foreign currency arrives unconverted. */
    private static InvoiceDeliveryPage.InvoiceTotal totalOf(Invoice invoice, String foreignCurrency) {
        if (invoice.amount() == null || invoice.amount().netValue() == 0) {
            return null;
        }
        if (foreignCurrency == null) {
            return totalOf(invoice.amount().netValue(), HALF_A_CENT);
        }
        double rate = invoice.exchangeRate() > 0 ? invoice.exchangeRate() : 1;
        // the price of a piece is rounded twice: in the invoice's currency and again after the conversion
        return totalOf(invoice.amount().netValue() * rate, HALF_A_CENT * (rate + 1));
    }

    private static InvoiceDeliveryPage.InvoiceTotal totalOf(double net, double roundingPerPiece) {
        return new InvoiceDeliveryPage.InvoiceTotal(Money.round(net), Money.format(net), roundingPerPiece);
    }

    private static String grossOf(Invoice invoice) {
        if (invoice.amount() == null) {
            return null;
        }
        String currency = isBlank(invoice.currency()) ? Price.DEFAULT_CURRENCY : invoice.currency().trim();
        return Money.format(invoice.amount().grossValue()) + " " + currency;
    }

    private static double netOf(InvoicePosition position) {
        return position.price() == null ? 0 : position.price().netValue();
    }

    private static String sellerName(BillingParty seller) {
        if (seller == null) {
            return null;
        }
        String person = trimToNull((seller.name() == null ? "" : seller.name()) + " "
                + (seller.surname() == null ? "" : seller.surname()));
        return isNotBlank(seller.company()) ? seller.company().trim() : person;
    }

    private String json(Map<String, Integer> waiting) {
        try {
            return objectMapper.writeValueAsString(waiting);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }

    private static String linesHref(String invoiceId) {
        return UriComponentsBuilder.fromPath(LINES).queryParam("invoiceId", invoiceId).build().encode().toUriString();
    }

    private static String detailsHref(String deliveryId) {
        return "/dashboard/deliveries/details?deliveryId=" + deliveryId;
    }

    private Store store(String storeId) {
        Store store = storesRepository.findById(storeId);
        if (store == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return store;
    }

    private String message(String key, Locale locale) {
        return messageSource.getMessage(key, null, locale);
    }

    private static String storeId() {
        return CustomSecurityContext.getStoreId();
    }
}
