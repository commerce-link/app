package pl.commercelink.products.information;

import io.awspring.cloud.sqs.listener.SqsMessageListenerContainer;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import pl.commercelink.pim.api.PimCatalog;
import pl.commercelink.pim.api.PimCatalogDescriptor;
import pl.commercelink.pim.api.PIMEntryAddedEvent;
import pl.commercelink.pim.api.PIMEntryDeletedEvent;
import pl.commercelink.products.ProductCatalogRepository;
import pl.commercelink.products.ProductRepository;
import pl.commercelink.provider.EventBindingRegistrar;
import pl.commercelink.starter.secrets.SecretsManager;
import pl.commercelink.taxonomy.TaxonomyCategoryEnrichment;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Configuration
public class PimCatalogRegistry {

    // a bulk creation of entries sends thousands of events, and every refresh downloads the whole index
    private static final Duration EVENT_REFRESH_DELAY = Duration.ofSeconds(60);

    private final PimCatalog catalog;
    private final List<SqsMessageListenerContainer<?>> containers = new ArrayList<>();

    // One thread: background refreshes never overlap one another. refreshPending is true while a refresh is queued
    // but not yet started, so requests that pile up yield at most one running and one queued refresh. The clone
    // announcement is the exception: it refreshes on the SQS listener thread (StoreEntryPinning.onCloneAnnounced),
    // so that refresh may run alongside a background one.
    private final ExecutorService refreshExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "pim-index-refresh");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean refreshPending = new AtomicBoolean(false);
    // separate from refreshPending, so that the scheduled refresh never waits for the delayed one: PIM's delay of a
    // clone announcement counts on every instance refreshing every 5 minutes
    private final AtomicBoolean eventRefreshPending = new AtomicBoolean(false);
    private final ApplicationEventPublisher events;
    private final Duration eventRefreshDelay;

    /** Test seam: wires the entry handlers onto an already built catalog. */
    PimCatalogRegistry(PimCatalog catalog, ProductRepository productRepository,
                       ProductCatalogRepository productCatalogRepository, Duration eventRefreshDelay) {
        this(catalog, productRepository, productCatalogRepository, event -> { }, eventRefreshDelay);
    }

    /** Test seam: as above, publishing {@link PimIndexRefreshed} to the given publisher. */
    PimCatalogRegistry(PimCatalog catalog, ProductRepository productRepository,
                       ProductCatalogRepository productCatalogRepository, ApplicationEventPublisher events,
                       Duration eventRefreshDelay) {
        this.catalog = catalog;
        this.events = events;
        this.eventRefreshDelay = eventRefreshDelay;
        registerEntryHandlers(productRepository, productCatalogRepository);
    }

    @Autowired
    @SuppressWarnings("unchecked")
    PimCatalogRegistry(SqsAsyncClient sqsAsyncClient, ProductRepository productRepository,
                       ProductCatalogRepository productCatalogRepository,
                       SecretsManager secretsManager, @Lazy TaxonomyCategoryEnrichment taxonomyCategoryEnrichment,
                       ApplicationEventPublisher events) {

        PimCatalogDescriptor descriptor = resolveDescriptor(
                ServiceLoader.load(PimCatalogDescriptor.class).stream().map(ServiceLoader.Provider::get).toList());

        Map<String, String> configuration = new HashMap<>();
        if (secretsManager.exists(descriptor.name())) {
            configuration.putAll(secretsManager.getSecret(descriptor.name(), Map.class));
        }

        this.catalog = descriptor.create(configuration, Map.of("sqsAsyncClient", sqsAsyncClient));
        this.events = events;
        this.eventRefreshDelay = EVENT_REFRESH_DELAY;

        registerEntryHandlers(productRepository, productCatalogRepository);

        catalog.onCategoryMatched(taxonomyCategoryEnrichment::applyMatch);

        EventBindingRegistrar.forDescriptors(List.of(descriptor))
                .withQueues(sqsAsyncClient, containers, catalog::dispatch)
                .register();
    }

    private void registerEntryHandlers(ProductRepository productRepository,
                                       ProductCatalogRepository productCatalogRepository) {
        StoreEntryPinning storeEntryPinning = new StoreEntryPinning(productRepository, productCatalogRepository);
        catalog.onEntryAdded(event -> onEntryAdded(event, storeEntryPinning, productRepository));
        catalog.onEntryDeleted(event -> onEntryDeleted(event, storeEntryPinning));
    }

    private void onEntryAdded(PIMEntryAddedEvent event, StoreEntryPinning storeEntryPinning,
                              ProductRepository productRepository) {
        if (event.ownerStoreId() == null) {
            attachEntryToProducts(event, productRepository);
        } else if (event.clonedFromPimId() != null && !event.clonedFromPimId().isBlank()) {
            // the delayed announcement of a new clone refreshes the copy itself, synchronously, so no background
            // refresh follows
            storeEntryPinning.onCloneAnnounced(event, catalog);
            return;
        } else {
            storeEntryPinning.onStoreEntryAnnounced(event, catalog);
        }
        // the in-memory index must learn about the entry; only after pinning, so lookups see a consistent state
        requestRefreshAfterEvent();
    }

    private void onEntryDeleted(PIMEntryDeletedEvent event, StoreEntryPinning storeEntryPinning) {
        storeEntryPinning.onEntryDeleted(event.pimId(), catalog);
        requestRefreshAfterEvent();
    }

    /** The first event asks for a refresh after the delay; the events that come before it starts share that refresh. */
    private void requestRefreshAfterEvent() {
        if (!eventRefreshPending.compareAndSet(false, true)) {
            return;
        }
        CompletableFuture.delayedExecutor(eventRefreshDelay.toMillis(), TimeUnit.MILLISECONDS, refreshExecutor)
                .execute(() -> {
                    eventRefreshPending.set(false);
                    requestRefresh();
                });
    }

    /**
     * Asks for an index refresh in the background. Coalescing: at most one refresh runs and one waits;
     * failures are logged and never reach the caller.
     */
    void requestRefresh() {
        if (!refreshPending.compareAndSet(false, true)) {
            return;
        }
        try {
            refreshExecutor.execute(() -> {
                refreshPending.set(false);
                try {
                    catalog.refresh();
                } catch (Exception e) {
                    if (shuttingDown()) {
                        // shutdownNow() on deploy interrupts a running refresh; that is not a failure
                        log.info("PIM index refresh interrupted by shutdown: {}", e.toString());
                    } else {
                        log.error("PIM index refresh failed", e);
                    }
                    return;
                }
                publishRefreshed();
            });
        } catch (RuntimeException e) {
            // executor already shut down
            refreshPending.set(false);
            log.warn("PIM index refresh not scheduled: {}", e.getMessage());
        }
    }

    // the listeners run on this refresh thread; one that fails must not stop the later refreshes
    private void publishRefreshed() {
        if (shuttingDown()) {
            return;
        }
        try {
            events.publishEvent(new PimIndexRefreshed());
        } catch (RuntimeException e) {
            if (shuttingDown()) {
                log.info("Handling of the PIM index refresh interrupted by shutdown: {}", e.toString());
            } else {
                log.error("Handling of the PIM index refresh failed", e);
            }
        }
    }

    private boolean shuttingDown() {
        return Thread.currentThread().isInterrupted() || refreshExecutor.isShutdown();
    }

    /** Global entries only: a store's own entries are pinned by {@link StoreEntryPinning}. */
    static void attachEntryToProducts(PIMEntryAddedEvent event, ProductRepository productRepository) {
        productRepository.findAllWithoutPimIdByEan(event.eans())
                .forEach(product -> {
                    product.setPimId(event.pimId());
                    if (event.brand() != null && !event.brand().isBlank()) {
                        product.setBrand(event.brand());
                    }
                    productRepository.save(product);
                });
    }

    static PimCatalogDescriptor resolveDescriptor(List<PimCatalogDescriptor> descriptors) {
        if (descriptors.isEmpty()) {
            throw new IllegalStateException(
                    "No PimCatalogDescriptor found on classpath — build with -Pdev (pim-dev) or add a PIM adapter to the pom");
        }
        if (descriptors.size() > 1) {
            throw new IllegalStateException("Multiple PimCatalogDescriptors found on classpath: "
                    + descriptors.stream().map(PimCatalogDescriptor::name).toList()
                    + " — exactly one PIM adapter is expected");
        }
        return descriptors.get(0);
    }

    @Bean
    PimCatalog pimCatalog() {
        return catalog;
    }

    @PostConstruct
    void start() {
        catalog.refresh();
        containers.forEach(SqsMessageListenerContainer::start);
    }

    @PreDestroy
    void stop() {
        containers.forEach(SqsMessageListenerContainer::stop);
        refreshExecutor.shutdownNow();
    }

    // every instance refreshes on its own: an SQS event reaches only one of the app instances. A fixed delay with a
    // random first start (1-5 minutes) keeps the instances from refreshing in the same second.
    @Scheduled(fixedDelay = 300_000,
            initialDelayString = "#{T(java.util.concurrent.ThreadLocalRandom).current().nextLong(60000, 300000)}")
    void refresh() {
        requestRefresh();
    }
}
