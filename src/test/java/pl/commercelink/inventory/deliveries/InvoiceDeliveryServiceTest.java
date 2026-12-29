package pl.commercelink.inventory.deliveries;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.invoicing.InvoicingProviderFactory;
import pl.commercelink.invoicing.api.BillingParty;
import pl.commercelink.invoicing.api.Invoice;
import pl.commercelink.invoicing.api.InvoicingProvider;
import pl.commercelink.invoicing.api.Price;
import pl.commercelink.stores.ConnectionMode;
import pl.commercelink.stores.FulfilmentConfiguration;
import pl.commercelink.stores.Integration;
import pl.commercelink.stores.IntegrationType;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoreSupplierConnection;
import pl.commercelink.stores.StoresRepository;
import pl.commercelink.web.dtos.DeliveryCreationForm;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InvoiceDeliveryServiceTest {

    private static final String STORE = "store-1";
    private static final String EAN = "5901234123457";

    @Mock
    private StoresRepository storesRepository;
    @Mock
    private InvoicingProviderFactory invoicingProviderFactory;
    @Mock
    private DeliveriesPlanningService deliveriesPlanningService;
    @Mock
    private DeliveryCreationService deliveryCreationService;
    @Mock
    private DeliveriesRepository deliveriesRepository;

    @Mock
    private InvoicingProvider invoicingProvider;
    @Spy
    private CounterpartyShortcuts counterpartyShortcuts = new CounterpartyShortcuts();

    @InjectMocks
    private InvoiceDeliveryService service;

    @Captor
    private ArgumentCaptor<DeliveryCreationForm> form;
    @Captor
    private ArgumentCaptor<Consumer<Delivery>> beforeSave;

    @Test
    void deliveryIsRecordedAsOrderedOutsideTheSystemWithTheInvoiceCosts() {
        // given
        when(deliveryCreationService.run(eq(STORE), form.capture(), beforeSave.capture())).thenReturn("delivery-1");

        // when
        String deliveryId = service.create(STORE, request());

        // then
        assertThat(deliveryId).isEqualTo("delivery-1");
        DeliveryCreationForm saved = form.getValue();
        assertThat(saved.getProvider()).isEqualTo("Acme");
        assertThat(saved.getExternalDeliveryId()).isEqualTo("ZAM/7");
        assertThat(saved.getEstimatedDeliveryAt()).isEqualTo(LocalDate.of(2027, 1, 12));
        assertThat(saved.getShippingCost()).isEqualTo(15);
        assertThat(saved.getPaymentCost()).isEqualTo(5);
        assertThat(saved.getPaymentTerms()).isEqualTo(14);
        assertThat(saved.getItems()).singleElement().satisfies(item -> {
            assertThat(item.getEan()).isEqualTo(EAN);
            assertThat(item.getRequestedQty()).isEqualTo(3);
            assertThat(item.getUnitCost()).isEqualTo(410);
        });
    }

    @Test
    void foreignInvoiceIsNotConvertedAgainBecauseItsLinesComeInLocalCurrency() {
        // given
        when(deliveryCreationService.run(eq(STORE), form.capture(), beforeSave.capture())).thenReturn("delivery-1");

        // when
        service.create(STORE, request("EUR"));

        // then
        assertThat(form.getValue().hasPricesInForeignCurrency()).isFalse();
    }

    @Test
    void invoiceIsLinkedAsProformaSoTheDeliveryStillWaitsForItsVatInvoice() {
        // given
        when(deliveryCreationService.run(eq(STORE), form.capture(), beforeSave.capture())).thenReturn("delivery-1");
        Delivery delivery = new Delivery(STORE, "ZAM/7", "Acme");

        // when
        service.create(STORE, request());
        beforeSave.getValue().accept(delivery);

        // then
        assertThat(delivery.getDocuments()).singleElement().satisfies(document -> {
            assertThat(document.getType()).isEqualTo(DocumentType.Proforma);
            assertThat(document.getId()).isEqualTo("inv-9");
            assertThat(document.getNumber()).isEqualTo("PRO/9/2026");
        });
        assertThat(delivery.isInvoiced()).isFalse();
        assertThat(delivery.getSourceInvoiceId()).isEqualTo("inv-9");
    }

    @Test
    void waitingPiecesCountOnlyOrderItems() {
        // given
        Allocation order = new Allocation();
        order.setType(AllocationType.Order);
        order.setEan(EAN);
        order.setQty(2);
        Allocation restock = new Allocation();
        restock.setType(AllocationType.Warehouse);
        restock.setEan(EAN);
        restock.setQty(10);
        Delivery planned = new Delivery(STORE, null, "Acme");
        planned.setItems(List.of(new DeliveryItem("Monitor", EAN, "MON-1", 399, List.of(order, restock))));
        when(deliveriesPlanningService.run(STORE, "Acme")).thenReturn(planned);

        // when / then
        assertThat(service.waitingForOrders(STORE, "Acme")).containsOnly(org.assertj.core.api.Assertions.entry(EAN, 2));
    }

    @Test
    void sellerWhoseShortcutIsConfiguredOnOneConnectionIsSuggested() {
        // given
        StoreSupplierConnection acme = connection("Acme");
        acme.setBillingShortcut("ACME-PL");
        storeWith(acme, connection("Beta"));

        // when / then
        assertThat(service.suggestedSupplier(STORE, invoiceFrom(seller("Acme Sp. z o.o.", "acme-pl")))).contains("Acme");
    }

    @Test
    void shortcutSharedByTwoConnectionsSuggestsNothing() {
        // given
        StoreSupplierConnection first = connection("Acme");
        first.setBillingShortcut("ACME-PL");
        StoreSupplierConnection second = connection("Beta");
        second.setBillingShortcut("ACME-PL");
        storeWith(first, second);

        // when / then
        assertThat(service.suggestedSupplier(STORE, invoiceFrom(seller("Acme Sp. z o.o.", "ACME-PL")))).isEmpty();
    }

    @Test
    void sellerNamedLikeOneConnectionIsSuggestedWhenNoShortcutAnswers() {
        // given
        StoreSupplierConnection labelled = connection("Beta");
        labelled.setLabel("Hurtownia Beta");
        storeWith(connection("Acme"), labelled);

        // when / then
        assertThat(service.suggestedSupplier(STORE, invoiceFrom(seller("hurtownia beta", "HB")))).contains("Beta");
    }

    @Test
    void disabledConnectionIsNeverSuggested() {
        // given
        StoreSupplierConnection acme = connection("Acme");
        acme.setEnabled(false);
        storeWith(acme);

        // when / then
        assertThat(service.suggestedSupplier(STORE, invoiceFrom(seller("Acme", "Acme")))).isEmpty();
    }

    @Test
    void shortcutMissingOnTheInvoiceIsReadFromTheSellersCard() {
        // given
        Store store = storeWith(connection("Acme"));
        store.setIntegrations(new ArrayList<>(List.of(new Integration(IntegrationType.INVOICING_PROVIDER, "any"))));
        when(invoicingProviderFactory.get(store)).thenReturn(invoicingProvider);
        when(invoicingProvider.fetchBillingPartyById("party-1")).thenReturn(seller("Inna nazwa", "Acme"));

        // when / then
        assertThat(service.suggestedSupplier(STORE, invoiceFrom(seller("Inna nazwa", null)))).contains("Acme");
    }

    @Test
    void sellerNoConnectionAnswersSuggestsNothing() {
        // given
        storeWith(connection("Acme"));

        // when / then
        assertThat(service.suggestedSupplier(STORE, invoiceFrom(seller("Ktoś inny", "KI")))).isEmpty();
    }

    private Store storeWith(StoreSupplierConnection... connections) {
        Store store = new Store();
        FulfilmentConfiguration fulfilment = new FulfilmentConfiguration();
        fulfilment.setSupplierConnections(new ArrayList<>(List.of(connections)));
        store.setFulfilmentConfiguration(fulfilment);
        when(storesRepository.findById(STORE)).thenReturn(store);
        return store;
    }

    private static StoreSupplierConnection connection(String name) {
        return new StoreSupplierConnection(name, ConnectionMode.GLOBAL);
    }

    private static BillingParty seller(String company, String shortcut) {
        return BillingParty.company("party-1", company, null, null, null, null, null, shortcut);
    }

    private static Invoice invoiceFrom(BillingParty seller) {
        return new Invoice("inv-9", "PRO/9/2026", "ZAM/7", new Price(1250, 1537.5), null, "PLN", 1.0, false, null,
                List.of(), seller, null);
    }

    private static InvoiceDeliveryRequest request() {
        return request("PLN");
    }

    private static InvoiceDeliveryRequest request(String currency) {
        Invoice invoice = new Invoice("inv-9", "PRO/9/2026", "ZAM/7", new Price(1250, 1537.5), "https://invoices.example/9",
                currency, 1.0, false, null, List.of(), null, null);
        return new InvoiceDeliveryRequest("Acme", "ZAM/7", LocalDate.of(2027, 1, 12), 1.23, 14, 15, 5,
                List.of(new InvoiceDeliveryLine("Monitor", EAN, "MON-1", 3, 410)), invoice);
    }
}
