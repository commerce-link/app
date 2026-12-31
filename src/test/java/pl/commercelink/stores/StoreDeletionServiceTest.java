package pl.commercelink.stores;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pl.commercelink.baskets.Basket;
import pl.commercelink.discounts.DiscountCode;
import pl.commercelink.discounts.Promotion;
import pl.commercelink.externaloffers.ExternalOfferLink;
import pl.commercelink.inventory.StoreInventoryCache;
import pl.commercelink.inventory.deliveries.Delivery;
import pl.commercelink.orders.Order;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.orders.OrderItemsRepository;
import pl.commercelink.orders.OrdersRepository;
import pl.commercelink.orders.event.OrderEvent;
import pl.commercelink.orders.event.OrderEventsRepository;
import pl.commercelink.orders.rma.RMA;
import pl.commercelink.orders.rma.RMACenter;
import pl.commercelink.orders.rma.RMACentersRepository;
import pl.commercelink.orders.rma.RMAItem;
import pl.commercelink.orders.rma.RMAItemsRepository;
import pl.commercelink.products.Product;
import pl.commercelink.products.ProductCatalog;
import pl.commercelink.products.ProductCatalogRepository;
import pl.commercelink.products.ProductRepository;
import pl.commercelink.warehouse.builtin.WarehouseDocument;
import pl.commercelink.warehouse.builtin.WarehouseDocumentItem;
import pl.commercelink.inventory.supplier.StoreSupplierFeedScheduler;
import pl.commercelink.inventory.supplier.SupplierProviderFactory;
import pl.commercelink.invoicing.InvoicingProviderFactory;
import pl.commercelink.marketplace.MarketplaceOrdersImportScheduler;
import pl.commercelink.marketplace.MarketplaceProviderFactory;
import pl.commercelink.marketplace.MarketplaceReturnsImportScheduler;
import pl.commercelink.notifications.StoreNotificationRecord;
import pl.commercelink.orders.filters.model.OwnedOrderFilters;
import pl.commercelink.payments.PaymentProviderFactory;
import pl.commercelink.pricelist.PricelistEventScheduler;
import pl.commercelink.receipts.ReceiptAttempt;
import pl.commercelink.receipts.ReceiptProviderFactory;
import pl.commercelink.scheduling.DailyScheduleExecutionCount;
import pl.commercelink.shipping.ShipmentTracking;
import pl.commercelink.shipping.ShippingProviderFactory;
import pl.commercelink.users.CognitoUserService;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StoreDeletionServiceTest {

    private static final String STORE_ID = "abc123def4";

    @Mock private StoresRepository storesRepository;
    @Mock private OrdersRepository ordersRepository;
    @Mock private OrderItemsRepository orderItemsRepository;
    @Mock private OrderEventsRepository orderEventsRepository;
    @Mock private ProductCatalogRepository productCatalogRepository;
    @Mock private ProductRepository productRepository;
    @Mock private RMACentersRepository rmaCentersRepository;
    @Mock private RMAItemsRepository rmaItemsRepository;
    @Mock private StoreWipeRepository wipeRepository;
    @Mock private StoreFilesWipe storeFilesWipe;
    @Mock private StoreInventoryCache storeInventoryCache;
    @Mock private CognitoUserService cognitoUserService;
    @Mock private SupplierProviderFactory supplierProviderFactory;
    @Mock private ShippingProviderFactory shippingProviderFactory;
    @Mock private InvoicingProviderFactory invoicingProviderFactory;
    @Mock private ReceiptProviderFactory receiptProviderFactory;
    @Mock private MarketplaceProviderFactory marketplaceProviderFactory;
    @Mock private PaymentProviderFactory paymentProviderFactory;
    @Mock private MarketplaceOrdersImportScheduler ordersImportScheduler;
    @Mock private MarketplaceReturnsImportScheduler returnsImportScheduler;
    @Mock private StoreSupplierFeedScheduler feedScheduler;
    @Mock private PricelistEventScheduler pricelistEventScheduler;

    private StoreDeletionService service;

    @BeforeEach
    void setUp() {
        service = new StoreDeletionService(storesRepository, ordersRepository, orderItemsRepository,
                orderEventsRepository, productCatalogRepository, productRepository, rmaCentersRepository,
                rmaItemsRepository, wipeRepository, storeFilesWipe, storeInventoryCache, cognitoUserService,
                supplierProviderFactory, shippingProviderFactory, invoicingProviderFactory, receiptProviderFactory,
                marketplaceProviderFactory, paymentProviderFactory,
                ordersImportScheduler, returnsImportScheduler, feedScheduler, pricelistEventScheduler);
        service.storesBucket = "stores";
    }

    private Store demoStore() {
        Store store = new Store();
        store.setStoreId(STORE_ID);
        store.setDemo(new DemoStoreMetadata("user@example.com", "2026-07-01T00:00:00Z", "2026-07-15T00:00:00Z"));
        return store;
    }

    @Test
    void deletingAStoreRemovesEveryScheduleItOwns() {
        // given
        Store store = demoStore();
        store.getMarketplaces().add(new MarketplaceIntegration("Allegro"));
        FulfilmentConfiguration fulfilment = new FulfilmentConfiguration();
        fulfilment.setSupplierConnections(List.of(new StoreSupplierConnection("Wortmann", ConnectionMode.OWN)));
        store.setFulfilmentConfiguration(fulfilment);
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        ProductCatalog catalog = new ProductCatalog(STORE_ID, "Demo");
        stubEmptyCascade();
        when(productCatalogRepository.findAll(STORE_ID)).thenReturn(List.of(catalog));
        when(productRepository.findAll(catalog)).thenReturn(List.of());

        // when
        boolean deleted = service.deleteDemoStore(STORE_ID);

        // then
        assertTrue(deleted);
        verify(ordersImportScheduler).delete(STORE_ID, "Allegro");
        verify(returnsImportScheduler).delete(STORE_ID, "Allegro");
        verify(feedScheduler).deleteSchedule(STORE_ID, "Wortmann");
        verify(pricelistEventScheduler).deleteSchedule(STORE_ID, catalog.getCatalogId());
    }

    private Store regularStore() {
        Store store = new Store();
        store.setStoreId(STORE_ID);
        return store;
    }

    private Store trialStore() {
        Store store = regularStore();
        store.setTrial(new TrialPeriod("owner@example.com", "2026-09-28T10:00:00Z", "2026-10-12T10:00:00Z"));
        return store;
    }

    private void stubEmptyCascade() {
        when(ordersRepository.findAll(STORE_ID)).thenReturn(List.of());
        when(productCatalogRepository.findAll(STORE_ID)).thenReturn(List.of());
        when(rmaCentersRepository.findByStoreId(STORE_ID)).thenReturn(List.of());
        when(wipeRepository.findRmas(STORE_ID)).thenReturn(List.of());
        when(wipeRepository.findWarehouseDocuments(STORE_ID)).thenReturn(List.of());
        when(wipeRepository.findWarehouseItems(STORE_ID)).thenReturn(List.of());
        when(wipeRepository.findWarehouseDocumentSequences(STORE_ID)).thenReturn(List.of());
        when(wipeRepository.findEmailTemplates(STORE_ID)).thenReturn(List.of());
        when(wipeRepository.findBaskets(STORE_ID)).thenReturn(List.of());
        when(wipeRepository.findDeliveries(STORE_ID)).thenReturn(List.of());
    }

    @Test
    void refusesToDeleteStoreWithoutDemoMarker() {
        // given
        Store regular = regularStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(regular);

        // when / then
        assertThrows(IllegalStateException.class, () -> service.deleteDemoStore(STORE_ID));
        verifyNoInteractions(wipeRepository, storeFilesWipe, storeInventoryCache);
    }

    @Test
    void ignoresMissingStore() {
        // given
        when(storesRepository.findById(STORE_ID)).thenReturn(null);

        // when
        service.deleteDemoStore(STORE_ID);

        // then
        verifyNoInteractions(wipeRepository, storeFilesWipe, storeInventoryCache);
    }

    @Test
    void deletesAllStoreResourcesAndStoreRecordLast() {
        // given
        Store store = demoStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        Order order = new Order();
        order.setStoreId(STORE_ID);
        order.setOrderId("order-1");
        when(ordersRepository.findAll(STORE_ID)).thenReturn(List.of(order));
        OrderItem orderItem = new OrderItem();
        orderItem.setOrderId("order-1");
        when(orderItemsRepository.findByOrderId("order-1")).thenReturn(List.of(orderItem));
        OrderEvent orderEvent = new OrderEvent();
        orderEvent.setOrderId("order-1");
        when(orderEventsRepository.findByOrderId("order-1")).thenReturn(List.of(orderEvent));
        ProductCatalog catalog = new ProductCatalog(STORE_ID, "Demo");
        when(productCatalogRepository.findAll(STORE_ID)).thenReturn(List.of(catalog));
        Product product = new Product();
        product.setCategoryId("cat-demo-" + STORE_ID);
        when(productRepository.findAll(catalog)).thenReturn(List.of(product));
        RMACenter sharedCenter = new RMACenter();
        sharedCenter.setStoreId("default");
        when(rmaCentersRepository.findByStoreId(STORE_ID)).thenReturn(List.of(sharedCenter));
        RMA rma = new RMA();
        rma.setStoreId(STORE_ID);
        rma.setRmaId("rma-1");
        when(wipeRepository.findRmas(STORE_ID)).thenReturn(List.of(rma));
        RMAItem rmaItem = new RMAItem();
        rmaItem.setRmaId("rma-1");
        when(rmaItemsRepository.findByRmaId("rma-1")).thenReturn(List.of(rmaItem));
        WarehouseDocument document = new WarehouseDocument();
        document.setStoreId(STORE_ID);
        document.setDocumentId("doc-1");
        when(wipeRepository.findWarehouseDocuments(STORE_ID)).thenReturn(List.of(document));
        WarehouseDocumentItem documentItem = new WarehouseDocumentItem();
        documentItem.setDocumentId("doc-1");
        when(wipeRepository.findWarehouseDocumentItems("doc-1")).thenReturn(List.of(documentItem));
        when(wipeRepository.findWarehouseItems(STORE_ID)).thenReturn(List.of());
        when(wipeRepository.findWarehouseDocumentSequences(STORE_ID)).thenReturn(List.of());
        when(wipeRepository.findEmailTemplates(STORE_ID)).thenReturn(List.of());
        Basket basket = new Basket();
        basket.setStoreId(STORE_ID);
        when(wipeRepository.findBaskets(STORE_ID)).thenReturn(List.of(basket));
        Delivery delivery = new Delivery();
        delivery.setStoreId(STORE_ID);
        when(wipeRepository.findDeliveries(STORE_ID)).thenReturn(List.of(delivery));

        // when
        boolean deleted = service.deleteDemoStore(STORE_ID);

        // then
        assertTrue(deleted);
        verify(cognitoUserService).deleteUser("user@example.com");
        verify(wipeRepository).deleteAll(List.of(basket));
        verify(wipeRepository).deleteAll(List.of(delivery));
        verify(wipeRepository).deleteAll(List.of(orderItem));
        verify(wipeRepository).deleteAll(List.of(orderEvent));
        verify(wipeRepository).deleteAll(List.of(order));
        verify(wipeRepository).deleteAll(List.of(product));
        verify(wipeRepository).deleteAll(List.of(catalog));
        verify(wipeRepository).deleteAll(List.of(rmaItem));
        verify(wipeRepository).deleteAll(List.of(rma));
        verify(wipeRepository).deleteAll(List.of(documentItem));
        verify(wipeRepository).deleteAll(List.of(document));
        verify(wipeRepository, never()).deleteAll(List.of(sharedCenter));
        verify(storeFilesWipe).deleteAllVersions("stores", STORE_ID + "/");
        InOrder lastStep = inOrder(storeInventoryCache, storesRepository);
        lastStep.verify(storeInventoryCache).evict(STORE_ID);
        lastStep.verify(storesRepository).delete(store);
    }

    @Test
    void keepsStoreRecordWhenAnyStepFails() {
        // given
        Store store = demoStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        doThrow(new RuntimeException("cognito down")).when(cognitoUserService).deleteUser(any());
        stubEmptyCascade();

        // when
        boolean deleted = service.deleteDemoStore(STORE_ID);

        // then
        assertFalse(deleted);
        verify(storesRepository, never()).delete(any(Store.class));
        verify(storeFilesWipe).deleteAllVersions("stores", STORE_ID + "/");
        verify(storeInventoryCache).evict(STORE_ID);
    }

    @Test
    void anyGuardDeletesRegularStore() {
        // given
        Store store = regularStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();

        // when
        boolean result = service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        assertTrue(result);
        verify(storesRepository).delete(store);
        verifyNoInteractions(cognitoUserService);
    }

    @Test
    void anyGuardStillDeletesCognitoUserForDemoStore() {
        // given
        Store store = demoStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();

        // when
        service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        verify(cognitoUserService).deleteUser("user@example.com");
    }

    @Test
    void deletesOwnerAccountOfTrialStore() {
        // given
        Store store = trialStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        assertTrue(deleted);
        verify(cognitoUserService).deleteStoreOwner("owner@example.com", STORE_ID);
        verify(cognitoUserService, never()).deleteUser(any());
        verify(storesRepository).delete(store);
    }

    @Test
    void endOfTheTrialDeletesTheStoreAndOnlyAnUnconfirmedAccount() {
        // given
        Store store = trialStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.TRIAL_ONLY);

        // then
        assertTrue(deleted);
        verify(cognitoUserService).deleteUnconfirmedStoreOwner("owner@example.com", STORE_ID);
        verifyNoMoreInteractions(cognitoUserService);
        verify(storesRepository).delete(store);
    }

    @Test
    void endOfTheTrialKeepsStoreRecordWhenUnconfirmedOwnerDeletionFails() {
        // given
        Store store = trialStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        doThrow(new RuntimeException("cognito down")).when(cognitoUserService).deleteUnconfirmedStoreOwner(any(), any());
        stubEmptyCascade();

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.TRIAL_ONLY);

        // then
        assertFalse(deleted);
        verify(storesRepository, never()).delete(any(Store.class));
    }

    @Test
    void keepsTrialStoreRecordWhenOwnerDeletionFails() {
        // given
        Store store = trialStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        doThrow(new RuntimeException("cognito down")).when(cognitoUserService).deleteStoreOwner(any(), any());
        stubEmptyCascade();

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        assertFalse(deleted);
        verify(storesRepository, never()).delete(any(Store.class));
    }

    @Test
    void demoOnlyGuardRefusesTrialStore() {
        // given
        when(storesRepository.findById(STORE_ID)).thenReturn(trialStore());

        // when / then
        assertThrows(IllegalStateException.class,
                () -> service.deleteStore(STORE_ID, StoreDeletionService.Guard.DEMO_ONLY));
        verifyNoInteractions(cognitoUserService, wipeRepository, storeFilesWipe);
    }

    @Test
    void deletesSecretsOfOwnSupplierConnectionsOnly() {
        // given
        Store store = demoStore();
        FulfilmentConfiguration fulfilment = new FulfilmentConfiguration();
        fulfilment.setSupplierConnections(List.of(
                new StoreSupplierConnection("Acme", ConnectionMode.GLOBAL),
                new StoreSupplierConnection("AcmeB", ConnectionMode.OWN)));
        store.setFulfilmentConfiguration(fulfilment);
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();

        // when
        service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        verify(supplierProviderFactory).deleteConfiguration(store, "AcmeB");
        verify(supplierProviderFactory, never()).deleteConfiguration(store, "Acme");
        verify(storesRepository).delete(store);
    }

    @Test
    void storeWithoutFulfilmentConfigurationDeletesNoSupplierSecrets() {
        // given
        Store store = demoStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();

        // when
        service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        verifyNoInteractions(supplierProviderFactory);
        verify(storesRepository).delete(store);
    }

    @Test
    void deletesEveryRecordTheStoreOwnsInItsOwnTables() {
        // given
        Store store = regularStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();
        ReceiptAttempt attempt = new ReceiptAttempt();
        when(wipeRepository.findReceiptAttempts(STORE_ID)).thenReturn(List.of(attempt));
        StoreNotificationRecord notification = new StoreNotificationRecord();
        when(wipeRepository.findStoreNotifications(STORE_ID)).thenReturn(List.of(notification));
        OwnedOrderFilters filters = new OwnedOrderFilters();
        when(wipeRepository.findOrderFilters(STORE_ID)).thenReturn(List.of(filters));
        ShipmentTracking tracking = new ShipmentTracking();
        when(wipeRepository.findShipmentTrackings(STORE_ID)).thenReturn(List.of(tracking));

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        assertTrue(deleted);
        verify(wipeRepository).deleteAll(List.of(attempt));
        verify(wipeRepository).deleteAll(List.of(notification));
        verify(wipeRepository).deleteAll(List.of(filters));
        verify(wipeRepository).deleteAll(List.of(tracking));
        verify(storeFilesWipe).deleteAllVersions("stores", STORE_ID + "/");
    }

    @Test
    void deletesStoreDiscountCodesAlsoUsedOnes() {
        // given
        Store store = regularStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();
        DiscountCode unused = new DiscountCode();
        DiscountCode used = new DiscountCode();
        used.setUsedCount(3);
        when(wipeRepository.findDiscountCodes(STORE_ID)).thenReturn(List.of(unused, used));

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        assertTrue(deleted);
        verify(wipeRepository).deleteAll(List.of(unused, used));
        verify(storesRepository).delete(store);
    }

    @Test
    void keepsStoreRecordWhenDiscountCodesCannotBeDeleted() {
        // given
        Store store = regularStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();
        when(wipeRepository.findDiscountCodes(STORE_ID)).thenThrow(new RuntimeException("throttled"));

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        assertFalse(deleted);
        verify(storesRepository, never()).delete(any(Store.class));
    }

    @Test
    void deletesStorePromotions() {
        // given
        Store store = regularStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();
        Promotion promotion = new Promotion();
        when(wipeRepository.findPromotions(STORE_ID)).thenReturn(List.of(promotion));

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        assertTrue(deleted);
        verify(wipeRepository).deleteAll(List.of(promotion));
        verify(storesRepository).delete(store);
    }

    @Test
    void keepsStoreRecordWhenPromotionsCannotBeDeleted() {
        // given
        Store store = regularStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();
        when(wipeRepository.findPromotions(STORE_ID)).thenThrow(new RuntimeException("throttled"));

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        assertFalse(deleted);
        verify(storesRepository, never()).delete(any(Store.class));
    }

    @Test
    void deletesStoreExternalOfferLinks() {
        // given
        Store store = regularStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();
        ExternalOfferLink link = new ExternalOfferLink();
        when(wipeRepository.findExternalOfferLinks(STORE_ID)).thenReturn(List.of(link));

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        assertTrue(deleted);
        verify(wipeRepository).deleteAll(List.of(link));
        verify(storesRepository).delete(store);
    }

    @Test
    void keepsStoreRecordWhenExternalOfferLinksCannotBeDeleted() {
        // given
        Store store = regularStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();
        when(wipeRepository.findExternalOfferLinks(STORE_ID)).thenThrow(new RuntimeException("throttled"));

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        assertFalse(deleted);
        verify(storesRepository, never()).delete(any(Store.class));
    }

    @Test
    void keepsScheduleExecutionCountsOfPayingStoreForBilling() {
        // given
        Store store = regularStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();

        // when
        service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        verify(wipeRepository, never()).findScheduleExecutionCounts(any());
        verify(storesRepository).delete(store);
    }

    @Test
    void endOfTheTrialDeletesOnlyTheCountsDatedAfterItsStartDay() {
        // given
        Store store = trialStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();
        DailyScheduleExecutionCount paidBefore = countOn("2026-09-27");
        DailyScheduleExecutionCount onTheStartDay = countOn("2026-09-28");
        DailyScheduleExecutionCount duringTheTrial = countOn("2026-09-29");
        when(wipeRepository.findScheduleExecutionCounts(STORE_ID))
                .thenReturn(List.of(paidBefore, onTheStartDay, duringTheTrial));

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.TRIAL_ONLY);

        // then
        assertTrue(deleted);
        verify(wipeRepository).deleteAll(List.of(duringTheTrial));
        verify(storesRepository).delete(store);
    }

    @Test
    void trialStartedCloseToMidnightUtcStartsOnThePolishDay() {
        // given
        Store store = trialStore();
        store.getTrial().setStartedAt("2026-09-28T22:30:00Z");
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();
        DailyScheduleExecutionCount onThePolishStartDay = countOn("2026-09-29");
        DailyScheduleExecutionCount duringTheTrial = countOn("2026-09-30");
        when(wipeRepository.findScheduleExecutionCounts(STORE_ID))
                .thenReturn(List.of(onThePolishStartDay, duringTheTrial));

        // when
        service.deleteStore(STORE_ID, StoreDeletionService.Guard.TRIAL_ONLY);

        // then
        verify(wipeRepository).deleteAll(List.of(duringTheTrial));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "not-a-date")
    void trialWithoutReadableStartKeepsEveryCount(String startedAt) {
        // given
        Store store = trialStore();
        store.getTrial().setStartedAt(startedAt);
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();
        DailyScheduleExecutionCount count = countOn("2026-09-29");
        lenient().when(wipeRepository.findScheduleExecutionCounts(STORE_ID)).thenReturn(List.of(count));

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.TRIAL_ONLY);

        // then
        assertTrue(deleted);
        verify(wipeRepository, never()).deleteAll(List.of(count));
        verify(storesRepository).delete(store);
    }

    private static DailyScheduleExecutionCount countOn(String date) {
        DailyScheduleExecutionCount count = new DailyScheduleExecutionCount();
        count.setExecutionDate(LocalDate.parse(date));
        return count;
    }

    @Test
    void deletesSecretsOfEveryIntegration() {
        // given
        Store store = regularStore();
        store.setConfigurationValue(IntegrationType.SHIPPING_PROVIDER, "Courier");
        store.setConfigurationValue(IntegrationType.INVOICING_PROVIDER, "Invoices");
        store.setConfigurationValue(IntegrationType.RECEIPT_PROVIDER, "Fiscal");
        store.getMarketplaces().add(new MarketplaceIntegration("Allegro"));
        store.addPaymentIntegration("PayU");
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        assertTrue(deleted);
        verify(shippingProviderFactory).deleteConfiguration(store, "Courier");
        verify(invoicingProviderFactory).deleteConfiguration(store, "Invoices");
        verify(receiptProviderFactory).deleteConfiguration(store, "Fiscal");
        verify(marketplaceProviderFactory).deleteConfiguration(store, "Allegro");
        verify(paymentProviderFactory).deleteConfiguration(store, "PayU");
    }

    @Test
    void storeWithoutIntegrationsDeletesNoIntegrationSecrets() {
        // given
        Store store = regularStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();

        // when
        service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        verifyNoInteractions(shippingProviderFactory, invoicingProviderFactory, receiptProviderFactory,
                marketplaceProviderFactory, paymentProviderFactory);
    }

    @Test
    void keepsStoreRecordWhenFilesCannotBeDeleted() {
        // given
        Store store = trialStore();
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();
        doThrow(new IllegalStateException("access denied")).when(storeFilesWipe).deleteAllVersions(any(), any());

        // when
        boolean deleted = service.deleteStore(STORE_ID, StoreDeletionService.Guard.TRIAL_ONLY);

        // then
        assertFalse(deleted);
        verify(storesRepository, never()).delete(any(Store.class));
    }

    @Test
    void trialOnlyGuardRefusesStoreWithoutTrial() {
        // given
        when(storesRepository.findById(STORE_ID)).thenReturn(regularStore());

        // when / then
        assertThrows(IllegalStateException.class,
                () -> service.deleteStore(STORE_ID, StoreDeletionService.Guard.TRIAL_ONLY));
        verifyNoInteractions(cognitoUserService, wipeRepository, storeFilesWipe);
    }

    @Test
    void trialOnlyGuardRefusesDemoStore() {
        // given
        when(storesRepository.findById(STORE_ID)).thenReturn(demoStore());

        // when / then
        assertThrows(IllegalStateException.class,
                () -> service.deleteStore(STORE_ID, StoreDeletionService.Guard.TRIAL_ONLY));
        verifyNoInteractions(cognitoUserService, wipeRepository, storeFilesWipe);
    }

    @Test
    void additionalShippingIntegrationsLoseTheirSettingsWithTheStore() {
        // given
        Store store = regularStore();
        store.setConfigurationValue(IntegrationType.SHIPPING_PROVIDER, "Courier");
        store.addAdditionalShippingIntegration("allegro");
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        stubEmptyCascade();

        // when
        service.deleteStore(STORE_ID, StoreDeletionService.Guard.ANY);

        // then
        verify(shippingProviderFactory).deleteConfiguration(store, "Courier");
        verify(shippingProviderFactory).deleteConfiguration(store, "allegro");
    }
}
