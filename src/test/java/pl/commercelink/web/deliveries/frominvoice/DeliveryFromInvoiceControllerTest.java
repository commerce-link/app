package pl.commercelink.web.deliveries.frominvoice;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.MessageSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import pl.commercelink.inventory.deliveries.Delivery;
import pl.commercelink.inventory.deliveries.DeliveryTaxResolver;
import pl.commercelink.inventory.deliveries.InvoiceDeliveryLine;
import pl.commercelink.inventory.deliveries.InvoiceDeliveryRequest;
import pl.commercelink.inventory.deliveries.InvoiceDeliveryService;
import pl.commercelink.inventory.supplier.SupplierChoice;
import pl.commercelink.inventory.supplier.SupplierLabelMap;
import pl.commercelink.inventory.supplier.SupplierLabels;
import pl.commercelink.invoicing.api.Invoice;
import pl.commercelink.invoicing.api.InvoicePosition;
import pl.commercelink.invoicing.api.Price;
import pl.commercelink.products.ProductCatalogRepository;
import pl.commercelink.products.ProductData;
import pl.commercelink.products.ProductDataResolver;
import pl.commercelink.starter.security.CustomSecurityContext;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryFromInvoiceControllerTest {

    private static final Locale PL = new Locale("pl");
    private static final String STORE = "store-1";
    private static final String EAN = "5901234123457";

    @Mock
    private InvoiceDeliveryService invoiceDeliveries;
    @Mock
    private StoresRepository storesRepository;
    @Mock
    private SupplierChoice supplierChoice;
    @Mock
    private SupplierLabels supplierLabels;
    @Mock
    private DeliveryTaxResolver taxResolver;
    @Mock
    private ProductDataResolver productDataResolver;
    @Mock
    private ProductCatalogRepository productCatalogRepository;
    @Mock
    private MessageSource messageSource;
    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @InjectMocks
    private DeliveryFromInvoiceController controller;

    @Captor
    private ArgumentCaptor<InvoiceDeliveryRequest> request;

    private MockedStatic<CustomSecurityContext> security;
    private final Store store = new Store();

    @BeforeEach
    void setUp() {
        security = mockStatic(CustomSecurityContext.class);
        security.when(CustomSecurityContext::getStoreId).thenReturn(STORE);
        when(storesRepository.findById(STORE)).thenReturn(store);
        when(invoiceDeliveries.isAvailable(STORE)).thenReturn(true);
        when(invoiceDeliveries.deliveryHolding(anyString(), anyString())).thenReturn(Optional.empty());
        when(invoiceDeliveries.waitingForOrders(anyString(), anyString())).thenReturn(Map.of());
        when(invoiceDeliveries.suggestedSupplier(anyString(), any())).thenReturn(Optional.empty());
        when(supplierChoice.resolve(eq(store), any(), any()))
                .thenReturn(new SupplierChoice.Resolution(null, "order.item.assign.supplier.required", null));
        when(messageSource.getMessage(anyString(), any(), any())).thenAnswer(call -> call.getArgument(0));
        when(supplierChoice.resolve(eq(store), eq("Acme"), any())).thenReturn(new SupplierChoice.Resolution("Acme", null, null));
        when(supplierLabels.forStoreId(STORE)).thenReturn(mock(SupplierLabelMap.class));
        when(taxResolver.resolveFor("Acme")).thenReturn(1.23);
    }

    @AfterEach
    void tearDown() {
        security.close();
    }

    @Test
    void singleInvoiceOfTheOrderNumberOpensThePanel() {
        // given
        when(invoiceDeliveries.findInvoicesByOrderNumber(STORE, "ZAM/7")).thenReturn(List.of(invoice()));

        // when
        String view = controller.start("ZAM/7", "number", new ExtendedModelMap(), PL);

        // then
        assertThat(view).isEqualTo("redirect:/dashboard/deliveries/from-invoice/lines?invoiceId=inv-9");
    }

    @Test
    void severalInvoicesOfTheOrderNumberAreOfferedToChooseFrom() {
        // given
        when(invoiceDeliveries.findInvoicesByOrderNumber(STORE, "ZAM/7")).thenReturn(List.of(invoice(), invoice()));
        ExtendedModelMap model = new ExtendedModelMap();

        // when
        String view = controller.start("ZAM/7", "number", model, PL);

        // then
        assertThat(view).isEqualTo("deliveries/from-invoice/start");
        assertThat(((InvoiceStartPage) model.get("page")).candidates())
                .extracting(InvoiceStartPage.Candidate::invoiceId, InvoiceStartPage.Candidate::gross)
                .containsExactly(tuple("inv-9", "1\u00a0531,35 PLN"), tuple("inv-9", "1\u00a0531,35 PLN"));
    }

    @Test
    void unknownInvoiceIsReportedAtTheField() {
        // given
        when(invoiceDeliveries.findInvoice(STORE, "404")).thenReturn(Optional.empty());
        ExtendedModelMap model = new ExtendedModelMap();

        // when
        controller.start("404", "id", model, PL);

        // then
        assertThat(model.get("errors")).isEqualTo(Map.of("ref", "deliveries.fromInvoice.start.error.notFound.id"));
    }

    @Test
    void panelStartsWithTheInvoiceQuantitiesAndNoDecisions() {
        // given
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenReturn(Optional.of(invoice()));
        ExtendedModelMap model = new ExtendedModelMap();

        // when
        String view = controller.lines("inv-9", model, new RedirectAttributesModelMap(), PL);

        // then
        assertThat(view).isEqualTo("deliveries/from-invoice/lines");
        InvoiceDeliveryForm form = (InvoiceDeliveryForm) model.get("form");
        assertThat(form.getExternalDeliveryId()).isEqualTo("ZAM/7");
        assertThat(form.getLines()).hasSize(2).allSatisfy(line -> assertThat(line.getRole()).isNull());
        assertThat(form.getLines().getFirst().getQty()).isEqualTo("3");
        assertThat(form.getLines().getFirst().getUnitCost()).isEqualTo("410.00");
    }

    @Test
    void savedPanelCreatesTheDeliveryAndOpensIt() {
        // given
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenReturn(Optional.of(invoice()));
        when(productDataResolver.ofEan(STORE, EAN)).thenReturn(Optional.of(
                new ProductData("Monitor 27", "Acme", "Monitory", "cat-1", EAN, "MON-PIM", null, null)));
        when(invoiceDeliveries.create(eq(STORE), request.capture())).thenReturn("delivery-1");
        InvoiceDeliveryForm form = form(line("PRODUCT", EAN, "", "3", "410.00"), line("SHIPPING", null, null, "1", "15.00"));

        // when
        String view = controller.save("inv-9", form, new ExtendedModelMap(), new RedirectAttributesModelMap(),
                new MockHttpServletResponse(), PL);

        // then
        assertThat(view).isEqualTo("redirect:/dashboard/deliveries/details?deliveryId=delivery-1");
        InvoiceDeliveryRequest saved = request.getValue();
        assertThat(saved.provider()).isEqualTo("Acme");
        assertThat(saved.shippingCost()).isEqualTo(15);
        assertThat(saved.paymentCost()).isZero();
        // the manufacturer code the operator left empty and the name come from the product behind the EAN
        assertThat(saved.lines()).containsExactly(new InvoiceDeliveryLine("Monitor 27", EAN, "MON-PIM", 3, 410));
    }

    @Test
    void typedManufacturerCodeIsKeptAndAnUnknownProductTakesTheInvoiceName() {
        // given
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenReturn(Optional.of(invoice()));
        when(productDataResolver.ofEan(STORE, EAN)).thenReturn(Optional.empty());
        when(invoiceDeliveries.create(eq(STORE), request.capture())).thenReturn("delivery-1");
        InvoiceDeliveryForm form = form(line("PRODUCT", EAN, "own-code", "3", "410.00"), line("SKIP", null, null, "1", "15.00"));

        // when
        controller.save("inv-9", form, new ExtendedModelMap(), new RedirectAttributesModelMap(),
                new MockHttpServletResponse(), PL);

        // then
        assertThat(request.getValue().lines()).singleElement().satisfies(line -> {
            assertThat(line.name()).isEqualTo("Towar z faktury");
            assertThat(line.mfn()).isEqualToIgnoringCase("own-code");
        });
    }

    @Test
    void undecidedLineAnswers422AndSavesNothing() {
        // given
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenReturn(Optional.of(invoice()));
        InvoiceDeliveryForm form = form(line("PRODUCT", EAN, "MON-1", "3", "410.00"), line("", null, null, "1", "15.00"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        ExtendedModelMap model = new ExtendedModelMap();

        // when
        String view = controller.save("inv-9", form, model, new RedirectAttributesModelMap(), response, PL);

        // then
        assertThat(view).isEqualTo("deliveries/from-invoice/lines");
        assertThat(response.getStatus()).isEqualTo(422);
        assertThat(((Map<?, ?>) model.get("errors")).keySet()).isEqualTo(java.util.Set.of("line-1-role"));
        verify(invoiceDeliveries, never()).create(anyString(), any());
    }

    @Test
    void invoiceAlreadyTurnedIntoADeliveryOpensThatDelivery() {
        // given
        when(invoiceDeliveries.deliveryHolding(STORE, "inv-9")).thenReturn(Optional.of("delivery-1"));
        InvoiceDeliveryForm form = form(line("PRODUCT", EAN, "MON-1", "3", "410.00"), line("SKIP", null, null, "1", "15.00"));

        // when
        String view = controller.save("inv-9", form, new ExtendedModelMap(), new RedirectAttributesModelMap(),
                new MockHttpServletResponse(), PL);

        // then
        assertThat(view).isEqualTo("redirect:/dashboard/deliveries/details?deliveryId=delivery-1");
        verify(invoiceDeliveries, never()).create(anyString(), any());
    }

    @Test
    void panelOfAnInvoiceLinkedToAnotherDeliveryOpensThatDelivery() {
        // given
        when(invoiceDeliveries.deliveryHolding(STORE, "inv-9")).thenReturn(Optional.of("delivery-1"));
        RedirectAttributesModelMap flash = new RedirectAttributesModelMap();

        // when
        String view = controller.lines("inv-9", new ExtendedModelMap(), flash, PL);

        // then
        assertThat(view).isEqualTo("redirect:/dashboard/deliveries/details?deliveryId=delivery-1");
        assertThat(flash.getFlashAttributes().toString()).contains("deliveries.fromInvoice.alreadyCreated");
        verify(invoiceDeliveries, never()).findInvoice(anyString(), anyString());
    }

    @Test
    void panelOfAnInvoiceThatChangedMeanwhileIsShownAnew() {
        // given
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenReturn(Optional.of(invoice()));
        InvoiceDeliveryForm form = form(line("PRODUCT", EAN, "MON-1", "3", "410.00"));

        // when
        String view = controller.save("inv-9", form, new ExtendedModelMap(), new RedirectAttributesModelMap(),
                new MockHttpServletResponse(), PL);

        // then
        assertThat(view).isEqualTo("redirect:/dashboard/deliveries/from-invoice/lines?invoiceId=inv-9");
        verify(invoiceDeliveries, never()).create(anyString(), any());
    }

    @Test
    void panelWarnsAboutADeliveryWithTheSameOrderNumber() {
        // given
        Delivery existing = sameNumberDelivery();
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenReturn(Optional.of(invoice()));
        when(invoiceDeliveries.suggestedSupplier(eq(STORE), any())).thenReturn(Optional.of("Acme"));
        when(invoiceDeliveries.deliveryWithOrderNumber(STORE, "Acme", "ZAM/7")).thenReturn(Optional.of(existing));
        ExtendedModelMap model = new ExtendedModelMap();

        // when
        controller.lines("inv-9", model, new RedirectAttributesModelMap(), PL);

        // then
        assertThat(((InvoiceDeliveryPage) model.get("page")).sameNumber()).isEqualTo(new InvoiceDeliveryPage.SameNumber(
                existing.getDeliveryId(), existing.getShortenedDeliveryId(), "20.12.2026",
                "/dashboard/deliveries/details?deliveryId=" + existing.getDeliveryId()));
    }

    @Test
    void panelWithoutASupplierDoesNotLookForTheOrderNumber() {
        // given
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenReturn(Optional.of(invoice()));
        ExtendedModelMap model = new ExtendedModelMap();

        // when
        controller.lines("inv-9", model, new RedirectAttributesModelMap(), PL);

        // then
        assertThat(((InvoiceDeliveryPage) model.get("page")).sameNumber()).isNull();
        verify(invoiceDeliveries, never()).deliveryWithOrderNumber(any(), any(), any());
    }

    @Test
    void sameOrderNumberWithoutConfirmationAnswers422AndSavesNothing() {
        // given
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenReturn(Optional.of(invoice()));
        when(invoiceDeliveries.deliveryWithOrderNumber(STORE, "Acme", "ZAM/7")).thenReturn(Optional.of(sameNumberDelivery()));
        InvoiceDeliveryForm form = form(line("PRODUCT", EAN, "MON-1", "3", "410.00"), line("SKIP", null, null, "1", "15.00"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        ExtendedModelMap model = new ExtendedModelMap();

        // when
        controller.save("inv-9", form, model, new RedirectAttributesModelMap(), response, PL);

        // then
        assertThat(response.getStatus()).isEqualTo(422);
        assertThat(model.get("errors")).isEqualTo(Map.of("confirmedDeliveryId", "deliveries.fromInvoice.error.sameNumber"));
        assertThat(((InvoiceDeliveryPage) model.get("page")).sameNumber()).isNotNull();
        verify(invoiceDeliveries, never()).create(anyString(), any());
    }

    @Test
    void confirmedSeparateDeliveryIsCreated() {
        // given
        Delivery existing = sameNumberDelivery();
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenReturn(Optional.of(invoice()));
        when(invoiceDeliveries.deliveryWithOrderNumber(STORE, "Acme", "ZAM/7")).thenReturn(Optional.of(existing));
        when(invoiceDeliveries.create(eq(STORE), any())).thenReturn("delivery-2");
        InvoiceDeliveryForm form = form(line("PRODUCT", EAN, "MON-1", "3", "410.00"), line("SKIP", null, null, "1", "15.00"));
        form.setConfirmedDeliveryId(existing.getDeliveryId());

        // when
        String view = controller.save("inv-9", form, new ExtendedModelMap(), new RedirectAttributesModelMap(),
                new MockHttpServletResponse(), PL);

        // then
        assertThat(view).isEqualTo("redirect:/dashboard/deliveries/details?deliveryId=delivery-2");
    }

    @Test
    void foreignInvoiceShowsItsCurrencyOnThePanel() {
        // given
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenReturn(Optional.of(invoice("EUR")));
        ExtendedModelMap model = new ExtendedModelMap();

        // when
        controller.lines("inv-9", model, new RedirectAttributesModelMap(), PL);

        // then
        InvoiceDeliveryPage page = (InvoiceDeliveryPage) model.get("page");
        assertThat(page.currency()).isEqualTo("PLN");
        assertThat(page.foreignCurrency()).isEqualTo("EUR");
    }

    @Test
    void panelCarriesTheInvoiceNetToCompareWith() {
        // when
        InvoiceDeliveryPage page = panelOf(invoice("PLN", new Price(1245, 1531.35), 1));

        // then
        assertThat(page.invoiceTotal()).isEqualTo(new InvoiceDeliveryPage.InvoiceTotal(1245, "1\u00a0245,00", 0.005));
    }

    @Test
    void foreignInvoiceTotalIsConvertedAtItsRate() {
        // when
        InvoiceDeliveryPage page = panelOf(invoice("EUR", new Price(1245, 1531.35), 4.25));

        // then
        assertThat(page.invoiceTotal().net()).isEqualTo(5291.25);
        assertThat(page.invoiceTotal().text()).isEqualTo("5\u00a0291,25");
        assertThat(page.invoiceTotal().roundingPerPiece()).isCloseTo(0.02625, within(1e-9));
    }

    @Test
    void invoiceWithoutATotalHasNothingToCompare() {
        // when / then
        assertThat(panelOf(invoice("PLN", null, 1)).invoiceTotal()).isNull();
        assertThat(panelOf(invoice("PLN", new Price(0, 0), 1)).invoiceTotal()).isNull();
    }

    @Test
    void invoicingSystemFailureGoesBackToTheStartWithAMessage() {
        // given
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenThrow(new IllegalStateException("timeout"));
        RedirectAttributesModelMap flash = new RedirectAttributesModelMap();

        // when
        String view = controller.lines("inv-9", new ExtendedModelMap(), flash, PL);

        // then
        assertThat(view).isEqualTo("redirect:/dashboard/deliveries/from-invoice");
        assertThat(flash.getFlashAttributes()).containsKey("orderNotice");
    }

    @Test
    void panelOpensWithoutASupplierWhenTheSellerIsNoneOfTheStores() {
        // given
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenReturn(Optional.of(invoice()));
        ExtendedModelMap model = new ExtendedModelMap();

        // when
        controller.lines("inv-9", model, new RedirectAttributesModelMap(), PL);

        // then
        assertThat(((InvoiceDeliveryForm) model.get("form")).getSupplier()).isNull();
        InvoiceDeliveryPage page = (InvoiceDeliveryPage) model.get("page");
        assertThat(page.supplierSuggested()).isFalse();
        assertThat(page.waitingJson()).isEqualTo("{}");
        verify(invoiceDeliveries, never()).waitingForOrders(anyString(), anyString());
    }

    @Test
    void supplierOfTheInvoiceSellerIsSuggestedWithItsWaitingGoods() {
        // given
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenReturn(Optional.of(invoice()));
        when(invoiceDeliveries.suggestedSupplier(eq(STORE), any())).thenReturn(Optional.of("Acme"));
        when(invoiceDeliveries.waitingForOrders(STORE, "Acme")).thenReturn(Map.of(EAN, 2));
        ExtendedModelMap model = new ExtendedModelMap();

        // when
        controller.lines("inv-9", model, new RedirectAttributesModelMap(), PL);

        // then
        assertThat(((InvoiceDeliveryForm) model.get("form")).getSupplier()).isEqualTo("Acme");
        InvoiceDeliveryPage page = (InvoiceDeliveryPage) model.get("page");
        assertThat(page.supplierSuggested()).isTrue();
        assertThat(page.waitingJson()).isEqualTo("{\"" + EAN + "\":2}");
    }

    @Test
    void panelWithoutASupplierAnswers422AtTheSupplierField() {
        // given
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenReturn(Optional.of(invoice()));
        InvoiceDeliveryForm form = form(line("PRODUCT", EAN, "MON-1", "3", "410.00"), line("SKIP", null, null, "1", "15.00"));
        form.setSupplier(null);
        MockHttpServletResponse response = new MockHttpServletResponse();
        ExtendedModelMap model = new ExtendedModelMap();

        // when
        controller.save("inv-9", form, model, new RedirectAttributesModelMap(), response, PL);

        // then
        assertThat(response.getStatus()).isEqualTo(422);
        assertThat(model.get("errors")).isEqualTo(Map.of("supplier", "order.item.assign.supplier.required"));
        assertThat(model.get("supplierErrorField")).isEqualTo("supplier");
        verify(invoiceDeliveries, never()).create(anyString(), any());
    }

    @Test
    void changedSupplierAnswersItsWaitingGoodsAndVatMultiplier() {
        // given
        when(invoiceDeliveries.waitingForOrders(STORE, "Acme")).thenReturn(Map.of(EAN, 2));

        // when
        SupplierHints hints = controller.supplier("Acme", null);

        // then
        assertThat(hints).isEqualTo(new SupplierHints(Map.of(EAN, 2), "1.23"));
    }

    @Test
    void supplierTheStoreCannotUseAnswersNoHints() {
        // when
        SupplierHints hints = controller.supplier("Ghost", null);

        // then
        assertThat(hints).isEqualTo(new SupplierHints(Map.of(), "1.23"));
    }

    private InvoiceDeliveryPage panelOf(Invoice invoice) {
        when(invoiceDeliveries.findInvoice(STORE, "inv-9")).thenReturn(Optional.of(invoice));
        ExtendedModelMap model = new ExtendedModelMap();
        controller.lines("inv-9", model, new RedirectAttributesModelMap(), PL);
        return (InvoiceDeliveryPage) model.get("page");
    }

    private static Delivery sameNumberDelivery() {
        Delivery delivery = new Delivery(STORE, "ZAM/7", "Acme");
        delivery.setOrderedAt(LocalDateTime.of(2026, 12, 20, 9, 30));
        return delivery;
    }

    private static Invoice invoice() {
        return invoice("PLN");
    }

    private static Invoice invoice(String currency) {
        return invoice(currency, new Price(1245, 1531.35), 1);
    }

    private static Invoice invoice(String currency, Price amount, double exchangeRate) {
        return new Invoice("inv-9", "PRO/9/2026", "ZAM/7", amount, "https://invoices.example/9",
                currency, exchangeRate, false, null,
                List.of(new InvoicePosition("p1", "Towar z faktury", 3, Price.fromNet(410)),
                        new InvoicePosition("p2", "Transport", 1, Price.fromNet(15))),
                null, null);
    }

    private static InvoiceDeliveryForm form(InvoiceDeliveryForm.Line... lines) {
        InvoiceDeliveryForm form = new InvoiceDeliveryForm();
        form.setSupplier("Acme");
        form.setExternalDeliveryId("ZAM/7");
        form.setEstimatedDeliveryAt("2027-01-12");
        form.setTax("1.23");
        form.setPaymentTerms("14");
        form.getLines().addAll(List.of(lines));
        return form;
    }

    private static InvoiceDeliveryForm.Line line(String role, String ean, String mfn, String qty, String unitCost) {
        InvoiceDeliveryForm.Line line = new InvoiceDeliveryForm.Line();
        line.setRole(role);
        line.setEan(ean);
        line.setMfn(mfn);
        line.setQty(qty);
        line.setUnitCost(unitCost);
        return line;
    }
}
