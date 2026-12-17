package pl.commercelink.products.information;

import org.junit.jupiter.api.Test;
import pl.commercelink.pim.api.PIMEntryAddedEvent;
import pl.commercelink.pim.api.PIMEntryDeletedEvent;
import pl.commercelink.pim.ScopedPimCatalog;
import pl.commercelink.products.CategoryDefinition;
import pl.commercelink.products.Product;
import pl.commercelink.products.ProductCatalog;
import pl.commercelink.products.ProductCatalogRepository;
import pl.commercelink.products.ProductRepository;
import pl.commercelink.pim.api.PimCatalog;
import pl.commercelink.pim.api.PimCatalogDescriptor;
import pl.commercelink.pim.api.PimEntry;
import pl.commercelink.pim.api.PimIdentifier;
import pl.commercelink.pim.api.PimIdentifierType;
import pl.commercelink.pim.api.PimView;
import pl.commercelink.provider.api.ProviderField;

import org.junit.jupiter.api.AfterEach;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.config.BeanExpressionContext;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.expression.StandardBeanExpressionResolver;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PimCatalogRegistryTest {

    // short, so a test sees the delayed refresh; a test that must run before any delayed refresh uses NEVER_ELAPSES
    private static final Duration EVENT_REFRESH_DELAY = Duration.ofMillis(200);
    private static final Duration NEVER_ELAPSES = Duration.ofHours(1);

    private final PimCatalogDescriptor realAdapter = descriptor("commercelink-pim");
    private final PimCatalogDescriptor devAdapter = descriptor("pim-dev");

    @Test
    void failsFastWhenNoDescriptorIsPresent() {
        // when / then
        assertThatThrownBy(() -> PimCatalogRegistry.resolveDescriptor(List.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No PimCatalogDescriptor found on classpath");
    }

    @Test
    void resolvesTheOnlyDescriptorPresent() {
        // when
        PimCatalogDescriptor resolved = PimCatalogRegistry.resolveDescriptor(List.of(devAdapter));

        // then
        assertThat(resolved).isSameAs(devAdapter);
    }

    @Test
    void failsFastNamingBothAdaptersWhenMoreThanOneIsPresent() {
        // when / then
        assertThatThrownBy(() -> PimCatalogRegistry.resolveDescriptor(List.of(devAdapter, realAdapter)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("commercelink-pim")
                .hasMessageContaining("pim-dev");
    }

    private final ProductRepository productRepository = mock(ProductRepository.class);
    private final ProductCatalogRepository productCatalogRepository = mock(ProductCatalogRepository.class);

    @Test
    void globalEntryAttachesToProductsOfEveryStore() {
        // given
        Product product = productWithEan("e1");
        when(productRepository.findAllWithoutPimIdByEan(List.of("e1"))).thenReturn(List.of(product));

        // when
        PimCatalogRegistry.attachEntryToProducts(event(), productRepository);

        // then
        assertThat(product.getPimId()).isEqualTo("pim-1");
        verify(productRepository).save(product);
    }

    @Test
    void globalEntryGivesItsBrandToTheAttachedProduct() {
        // given
        Product product = productWithEan("e1");
        when(productRepository.findAllWithoutPimIdByEan(List.of("e1"))).thenReturn(List.of(product));

        // when
        PimCatalogRegistry.attachEntryToProducts(event(), productRepository);

        // then
        assertThat(product.getBrand()).isEqualTo("Logitech");
    }

    @Test
    void globalEntryWithoutBrandKeepsTheProductsBrand() {
        // given
        Product product = productWithEan("e1");
        product.setBrand("Razer");
        when(productRepository.findAllWithoutPimIdByEan(List.of("e1"))).thenReturn(List.of(product));

        // when
        PimCatalogRegistry.attachEntryToProducts(
                new PIMEntryAddedEvent("pim-1", null, List.of("e1"), List.of("m1"), null, null), productRepository);

        // then
        assertThat(product.getPimId()).isEqualTo("pim-1");
        assertThat(product.getBrand()).isEqualTo("Razer");
    }

    private static Product productWithEan(String ean) {
        Product product = new Product();
        product.setEan(ean);
        return product;
    }

    private final PimCatalog catalogMock = mock(PimCatalog.class);
    private PimCatalogRegistry registry;

    @AfterEach
    void stopRegistry() {
        if (registry != null) {
            registry.stop();
        }
    }

    private Consumer<PIMEntryAddedEvent> entryAddedHandler() {
        return entryAddedHandler(EVENT_REFRESH_DELAY);
    }

    @SuppressWarnings("unchecked")
    private Consumer<PIMEntryAddedEvent> entryAddedHandler(Duration eventRefreshDelay) {
        registry = new PimCatalogRegistry(catalogMock, productRepository, productCatalogRepository, eventRefreshDelay);
        ArgumentCaptor<Consumer<PIMEntryAddedEvent>> captor = ArgumentCaptor.forClass(Consumer.class);
        verify(catalogMock).onEntryAdded(captor.capture());
        return captor.getValue();
    }

    @SuppressWarnings("unchecked")
    private Consumer<PIMEntryDeletedEvent> entryDeletedHandler() {
        ArgumentCaptor<Consumer<PIMEntryDeletedEvent>> captor = ArgumentCaptor.forClass(Consumer.class);
        verify(catalogMock).onEntryDeleted(captor.capture());
        return captor.getValue();
    }

    private static PIMEntryAddedEvent event() {
        return new PIMEntryAddedEvent("pim-1", "Logitech", List.of("e1"), List.of("m1"), null, null);
    }

    private static PIMEntryAddedEvent storeEvent() {
        return new PIMEntryAddedEvent("pim-2", "Logitech", List.of("5900000000011"), List.of(), "s1", null);
    }

    @Test
    void entryAddedTriggersAnIndexRefreshAfterPinning() {
        // given
        Product product = productWithEan("e1");
        when(productRepository.findAllWithoutPimIdByEan(List.of("e1"))).thenReturn(List.of(product));

        // when
        entryAddedHandler().accept(event());

        // then
        var order = inOrder(productRepository, catalogMock);
        order.verify(productRepository).save(product);
        order.verify(catalogMock, timeout(2000)).refresh();
    }

    @Test
    void burstOfAddedAndDeletedEventsGivesOneRefresh() {
        // given
        when(catalogMock.withStoreData("s1")).thenReturn(mock(PimView.class));
        Consumer<PIMEntryAddedEvent> added = entryAddedHandler();
        Consumer<PIMEntryDeletedEvent> deleted = entryDeletedHandler();

        // when
        for (int i = 0; i < 10; i++) {
            added.accept(event());
            added.accept(storeEvent());
            deleted.accept(new PIMEntryDeletedEvent("pim-2"));
        }

        // then
        verify(catalogMock, after(600).times(1)).refresh();
    }

    @Test
    void eventAfterTheDelayedRefreshGivesAnotherOne() {
        // given
        Consumer<PIMEntryAddedEvent> handler = entryAddedHandler();
        handler.accept(event());
        verify(catalogMock, timeout(2000)).refresh();

        // when
        handler.accept(event());

        // then
        verify(catalogMock, timeout(2000).times(2)).refresh();
    }

    @Test
    void globalEntryPinsWithoutWaitingForTheRefresh() {
        // given
        Product product = productWithEan("e1");
        when(productRepository.findAllWithoutPimIdByEan(List.of("e1"))).thenReturn(List.of(product));

        // when
        entryAddedHandler(NEVER_ELAPSES).accept(event());

        // then
        verify(productRepository).save(product);
        assertThat(product.getPimId()).isEqualTo("pim-1");
        verify(catalogMock, after(200).never()).refresh();
    }

    @Test
    void storeEntryPinsWithoutWaitingForTheRefresh() {
        // given
        storeProduct("other");
        Product product = productWithEan("5900000000011");
        when(catalogMock.withStoreData("s1")).thenReturn(mock(PimView.class));
        when(productRepository.findAllByEanInCategories(List.of("c1"), List.of("5900000000011")))
                .thenReturn(List.of(product));

        // when
        entryAddedHandler(NEVER_ELAPSES).accept(storeEvent());

        // then
        verify(productRepository).save(product);
        assertThat(product.getPimId()).isEqualTo("pim-2");
        verify(catalogMock, after(200).never()).refresh();
    }

    // PIM announces a clone 420 s after it was made, counting on every instance's 5-minute refresh to load it first
    @Test
    void scheduledRefreshDoesNotWaitForTheDelayedOne() {
        // given
        entryAddedHandler(NEVER_ELAPSES).accept(event());

        // when
        registry.refresh();

        // then
        verify(catalogMock, timeout(2000)).refresh();
    }

    @Test
    void refreshFailureDoesNotFailTheEventHandler() {
        // given
        Product product = productWithEan("e1");
        when(productRepository.findAllWithoutPimIdByEan(List.of("e1"))).thenReturn(List.of(product));
        doThrow(new IllegalStateException("pim down")).when(catalogMock).refresh();

        // when
        entryAddedHandler().accept(event());

        // then
        verify(catalogMock, timeout(2000)).refresh();
        assertThat(product.getPimId()).isEqualTo("pim-1");
        verify(productRepository).save(product);
    }

    @Test
    void globalEntryEventBehavesAsBefore() {
        // given
        Product product = productWithEan("e1");
        when(productRepository.findAllWithoutPimIdByEan(List.of("e1"))).thenReturn(List.of(product));

        // when
        entryAddedHandler().accept(event());

        // then
        assertThat(product.getPimId()).isEqualTo("pim-1");
        verify(productRepository, never()).findAllByPimId(any());
        verify(productRepository, never()).detachPimFromProducts(any());
        verify(productRepository, never()).findAllByEanInCategories(any(), any());
        verify(catalogMock, timeout(2000)).refresh();
    }

    @Test
    void deletedEventRefreshesTheIndex() {
        // given
        registry = new PimCatalogRegistry(catalogMock, productRepository, productCatalogRepository, EVENT_REFRESH_DELAY);

        // when
        entryDeletedHandler().accept(new PIMEntryDeletedEvent("pim-1"));

        // then
        var order = inOrder(productRepository, catalogMock);
        order.verify(productRepository).detachPimFromProducts("pim-1");
        order.verify(catalogMock, timeout(2000)).refresh();
    }

    @Test
    void scheduledRefreshUsesAFixedDelayWithARandomStart() throws Exception {
        // when
        Scheduled scheduled = PimCatalogRegistry.class.getDeclaredMethod("refresh").getAnnotation(Scheduled.class);

        // then
        assertThat(scheduled.cron()).isEmpty();
        assertThat(scheduled.fixedDelay()).isEqualTo(300_000);
        assertThat(scheduled.initialDelayString()).isNotBlank();
        Object resolved = new StandardBeanExpressionResolver().evaluate(
                scheduled.initialDelayString(), new BeanExpressionContext(new DefaultListableBeanFactory(), null));
        assertThat(Long.parseLong(String.valueOf(resolved))).isBetween(60_000L, 299_999L);
    }

    @Test
    void refreshInterruptedByShutdownIsNotAnError() throws Exception {
        // given
        CountDownLatch refreshStarted = new CountDownLatch(1);
        CountDownLatch neverReleased = new CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        doAnswer(invocation -> {
            worker.set(Thread.currentThread());
            refreshStarted.countDown();
            try {
                neverReleased.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException("interrupted", e);
            }
            return null;
        }).when(catalogMock).refresh();
        registry = new PimCatalogRegistry(catalogMock, productRepository, productCatalogRepository, EVENT_REFRESH_DELAY);

        try (CapturedLogs logs = CapturedLogs.of(PimCatalogRegistry.class)) {
            registry.requestRefresh();
            assertThat(refreshStarted.await(2, TimeUnit.SECONDS)).isTrue();

            // when
            registry.stop();
            worker.get().join(2000);
            assertThat(worker.get().isAlive()).isFalse();

            // then
            assertThat(logs.errors()).isEmpty();
        }
    }

    @Test
    void genuineRefreshFailureIsStillLoggedAsOneError() throws Exception {
        // given
        doThrow(new IllegalStateException("index unreachable")).when(catalogMock).refresh();
        registry = new PimCatalogRegistry(catalogMock, productRepository, productCatalogRepository, EVENT_REFRESH_DELAY);

        try (CapturedLogs logs = CapturedLogs.of(PimCatalogRegistry.class)) {
            // when
            registry.requestRefresh();

            // then: shutdown only after the error is observed, so the executor is still live when the worker logs
            assertThat(logs.awaitErrors(1, Duration.ofSeconds(2))).containsExactly("PIM index refresh failed");
        } finally {
            registry.stop();
        }
    }

    @Test
    void scheduledRefreshGoesThroughTheCoalescingExecutor() {
        // given
        registry = new PimCatalogRegistry(catalogMock, productRepository, productCatalogRepository, EVENT_REFRESH_DELAY);

        // when
        registry.refresh();

        // then
        verify(catalogMock, timeout(2000)).refresh();
    }

    @Test
    @SuppressWarnings("unchecked")
    void cloneEventRefreshesBeforeMoving() {
        // given
        PimCatalog copy = ScopedPimCatalog.of(
                ScopedPimCatalog.globalEntry("S", "5900000000011", null, "cat"),
                ScopedPimCatalog.cloneEntry("C", "s1", "S", "5900000000011", null, "cat"));
        Product product = storeProduct("S");
        registry = new PimCatalogRegistry(copy, productRepository, productCatalogRepository, EVENT_REFRESH_DELAY);
        ArgumentCaptor<Consumer<PIMEntryAddedEvent>> captor = ArgumentCaptor.forClass(Consumer.class);
        verify(copy).onEntryAdded(captor.capture());

        // when
        captor.getValue().accept(new PIMEntryAddedEvent("C", "Brand", List.of("5900000000011"), List.of(), "s1", "S"));

        // then
        assertThat(product.getPimId()).isEqualTo("C");
        var order = inOrder(copy, productRepository);
        order.verify(copy).refresh();
        order.verify(productRepository).save(product);
        // the handler already refreshed synchronously: no background refresh follows
        verify(copy, after(600).times(1)).refresh();
    }

    @Test
    @SuppressWarnings("unchecked")
    void blankSourceIsAPlainStoreEvent() {
        // given
        PimCatalog copy = ScopedPimCatalog.of(
                ScopedPimCatalog.globalEntry("S", "5900000000011", null, "cat"),
                ScopedPimCatalog.cloneEntry("C", "s1", "S", "5900000000011", null, "cat"));
        Product product = storeProduct("S");
        registry = new PimCatalogRegistry(copy, productRepository, productCatalogRepository, EVENT_REFRESH_DELAY);
        ArgumentCaptor<Consumer<PIMEntryAddedEvent>> captor = ArgumentCaptor.forClass(Consumer.class);
        verify(copy).onEntryAdded(captor.capture());

        // when
        captor.getValue().accept(new PIMEntryAddedEvent("C", "Brand", List.of("5900000000011"), List.of(), "s1", " "));

        // then: the code matching of a plain store event, then its background refresh; no move from the source
        verify(productRepository).findAllByEanInCategories(List.of("c1"), List.of("5900000000011"));
        verify(copy, timeout(2000)).refresh();
        assertThat(product.getPimId()).isEqualTo("S");
        verify(productRepository, never()).findAllByPimId("S");
        verify(productRepository, never()).save(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void codeChangeEventOfACloneIsAPlainStoreEvent() {
        // given
        PimCatalog copy = ScopedPimCatalog.of(
                ScopedPimCatalog.globalEntry("S", "5900000000011", null, "cat"),
                ScopedPimCatalog.cloneEntry("C", "s1", "S", "5900000000011", null, "cat"));
        Product product = storeProduct("S");
        registry = new PimCatalogRegistry(copy, productRepository, productCatalogRepository, EVENT_REFRESH_DELAY);
        ArgumentCaptor<Consumer<PIMEntryAddedEvent>> captor = ArgumentCaptor.forClass(Consumer.class);
        verify(copy).onEntryAdded(captor.capture());

        // when
        captor.getValue().accept(new PIMEntryAddedEvent("C", "Brand", List.of("5900000000011"), List.of(), "s1", null));

        // then
        verify(copy, timeout(2000)).refresh();
        assertThat(product.getPimId()).isEqualTo("S");
        verify(productRepository, never()).findAllByPimId("S");
        verify(productRepository, never()).save(any());
    }

    // a product of store s1 (category c1) pinned to pimId, by a sibling code no entry has
    private Product storeProduct(String pimId) {
        Product product = new Product();
        product.setCategoryId("c1");
        product.setProductId("p1");
        product.setPimId(pimId);
        product.setEan("5900000000099");
        Product projection = new Product();
        projection.setCategoryId("c1");
        projection.setProductId("p1");
        projection.setPimId(pimId);
        when(productRepository.findAllByPimId(pimId)).thenReturn(List.of(projection));
        when(productRepository.findByProductId("c1", "p1")).thenReturn(product);
        ProductCatalog catalog = new ProductCatalog();
        catalog.setStoreId("s1");
        CategoryDefinition category = new CategoryDefinition();
        category.setCategoryId("c1");
        catalog.getCategories().add(category);
        when(productCatalogRepository.findAll("s1")).thenReturn(List.of(catalog));
        return product;
    }

    private static PimCatalogDescriptor descriptor(String name) {
        return new PimCatalogDescriptor() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String displayName() {
                return name;
            }

            @Override
            public List<ProviderField> configurationFields() {
                return List.of();
            }

            @Override
            public PimCatalog create(Map<String, String> configuration) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);

    private PimCatalogRegistry registryPublishingTo(ApplicationEventPublisher publisher) {
        return new PimCatalogRegistry(catalogMock, productRepository, productCatalogRepository, publisher, EVENT_REFRESH_DELAY);
    }

    @Test
    void successfulRefreshPublishesPimIndexRefreshed() {
        // given
        registry = registryPublishingTo(events);

        // when
        registry.requestRefresh();

        // then
        var order = inOrder(catalogMock, events);
        order.verify(catalogMock, timeout(2000)).refresh();
        order.verify(events, timeout(2000)).publishEvent(isA(PimIndexRefreshed.class));
    }

    @Test
    void failedRefreshPublishesNothing() {
        // given
        doThrow(new IllegalStateException("index unreachable")).when(catalogMock).refresh();
        registry = registryPublishingTo(events);

        // when -- the second refresh starts only after the first one finished, on the single refresh thread
        registry.requestRefresh();
        verify(catalogMock, timeout(2000)).refresh();
        registry.requestRefresh();

        // then
        verify(catalogMock, timeout(2000).times(2)).refresh();
        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    void failingListenerIsLoggedAndLaterRefreshesStillRun() {
        // given
        doThrow(new IllegalStateException("regroup failed")).doNothing().when(events).publishEvent(any(Object.class));
        registry = registryPublishingTo(events);

        try (CapturedLogs logs = CapturedLogs.of(PimCatalogRegistry.class)) {
            // when
            registry.requestRefresh();
            verify(events, timeout(2000)).publishEvent(isA(PimIndexRefreshed.class));
            registry.requestRefresh();

            // then -- the second publication follows the first one's logging, and logs nothing itself
            verify(catalogMock, timeout(2000).times(2)).refresh();
            verify(events, timeout(2000).times(2)).publishEvent(isA(PimIndexRefreshed.class));
            assertThat(logs.errors()).containsExactly("Handling of the PIM index refresh failed");
        }
    }

    @Test
    void startupRefreshPublishesNothing() {
        // given
        registry = registryPublishingTo(events);

        // when
        registry.start();

        // then
        verify(catalogMock).refresh();
        verify(events, never()).publishEvent(any(Object.class));
    }

    private static PimEntry pimEntry(String pimId, String gtin, String ownerStoreId) {
        return new PimEntry(pimId, List.of(new PimIdentifier(gtin, PimIdentifierType.GTIN)), "Brand", "Name",
                null, null, true, null, null, null, ownerStoreId);
    }
}
