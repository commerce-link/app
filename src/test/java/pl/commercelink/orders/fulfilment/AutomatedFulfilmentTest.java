package pl.commercelink.orders.fulfilment;

import io.awspring.cloud.sqs.operations.SqsTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import pl.commercelink.inventory.Inventory;
import pl.commercelink.inventory.InventoryKey;
import pl.commercelink.inventory.InventoryView;
import pl.commercelink.inventory.MatchedInventory;
import pl.commercelink.inventory.supplier.InventoryItem;
import pl.commercelink.inventory.supplier.SupplierRegistry;
import pl.commercelink.inventory.supplier.api.ShippingCostPolicy;
import pl.commercelink.orders.Order;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.orders.OrderItemsRepository;
import pl.commercelink.orders.OrderLifecycle;
import pl.commercelink.orders.OrdersRepository;
import pl.commercelink.stores.ConnectionMode;
import pl.commercelink.stores.FulfilmentConfiguration;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoreSupplierConnection;
import pl.commercelink.stores.StoresRepository;
import pl.commercelink.stores.SupplierScope;
import pl.commercelink.warehouse.WarehouseFulfilmentService;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static pl.commercelink.orders.fulfilment.FulfilmentTestFixtures.supplier;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AutomatedFulfilmentTest {

    private static final String STORE_ID = "store-1";
    private static final String ORDER_ID = "order-1";
    private static final String EAN = "5900000000014";
    private static final String OTHER_EAN = "5900000000021";

    @Mock
    private Inventory inventory;
    @Mock
    private InventoryView warehouseView;
    @Mock
    private InventoryView supplierView;
    @Mock
    private OrdersRepository ordersRepository;
    @Mock
    private OrderLifecycle orderLifecycle;
    @Mock
    private OrderItemsRepository orderItemsRepository;
    @Mock
    private WarehouseFulfilmentService warehouseFulfilmentService;
    @Mock
    private StoresRepository storesRepository;
    @Mock
    private SupplierRegistry supplierRegistry;
    @Mock
    private SqsTemplate sqsTemplate;
    @Mock
    private AllocationCatalogRules catalogRules;
    @Mock
    private AllocationCatalogRules.ForStore thresholds;
    private AutomatedFulfilment fulfilment;
    @Captor
    private ArgumentCaptor<List<OrderItem>> saved;

    private final Store store = new Store();

    @BeforeEach
    void setUp() {
        // both steps are the real ones, handed over as outside production (at once, no queue): the suite pins what
        // a run leaves on the items
        fulfilment = new AutomatedFulfilment(storesRepository, ordersRepository,
                new AutomatedOrderFulfilment(inventory, ordersRepository, orderLifecycle, orderItemsRepository,
                        warehouseFulfilmentService),
                new SupplierAllocationEventPublisher("localhost", sqsTemplate,
                        new AutomatedSupplierFulfilment(inventory, ordersRepository, orderLifecycle,
                                orderItemsRepository, warehouseFulfilmentService, supplierRegistry, catalogRules)));
        store.setStoreId(STORE_ID);
        FulfilmentConfiguration configuration = new FulfilmentConfiguration();
        configuration.setSupplierConnections(new ArrayList<>(List.of(allocating("Acme"), allocating("Beta"))));
        store.setFulfilmentConfiguration(configuration);

        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        when(ordersRepository.findById(STORE_ID, ORDER_ID)).thenReturn(new Order());
        when(inventory.withWarehouseDataOnly(STORE_ID)).thenReturn(warehouseView);
        when(warehouseView.findByEan(anyString())).thenReturn(MatchedInventory.empty(new InventoryKey()));
        when(warehouseFulfilmentService.run(any(), any())).thenReturn(List.of());
        when(inventory.withEnabledSuppliersOnly(STORE_ID, SupplierScope.AUTOMATED_ALLOCATION)).thenReturn(supplierView);
        when(supplierView.findByEan(anyString())).thenReturn(MatchedInventory.empty(new InventoryKey()));
        when(catalogRules.forStore(store)).thenReturn(thresholds);
        when(thresholds.hasAllocatingCategories()).thenReturn(true);
        when(thresholds.minProfitOf(any())).thenReturn(OptionalInt.of(20));
        when(supplierRegistry.get("Acme")).thenReturn(supplier("Acme", new ShippingCostPolicy.Free()));
        when(supplierRegistry.get("Beta")).thenReturn(supplier("Beta", new ShippingCostPolicy.Free()));
    }

    @Test
    void suppliersAreNotReadWhenNoneAllocatesAutomatically() {
        // given
        store.getSupplierConnections().forEach(connection -> connection.setAutomatedOrderAllocation(false));

        // when
        fulfilment.run(STORE_ID, List.of(item(EAN, 1, 200)));

        // then
        verify(inventory, never()).withEnabledSuppliersOnly(any(), any());
        verify(orderItemsRepository, never()).batchSave(any());
    }

    @Test
    void itemTheWarehouseLeftGoesToTheCheapestOfferLeavingTheMinProfit() {
        // given
        offers(EAN, offer(EAN, "Acme", 100, 5), offer(EAN, "Beta", 90, 5));
        OrderItem item = item(EAN, 1, 200);

        // when
        fulfilment.run(STORE_ID, List.of(item));

        // then
        verify(orderItemsRepository).batchSave(saved.capture());
        assertThat(saved.getValue()).containsExactly(item);
        assertThat(item.isInAllocation()).isTrue();
        assertThat(item.getDeliveryId()).isEqualTo("Beta");
        assertThat(item.getEan()).isEqualTo(EAN);
    }

    @Test
    void cheaperWholeBelowTheMinProfitLosesToADearerOneLeavingIt() {
        // given: Acme's 150 net is 184.50 gross and leaves 15.50 of the 20 required; Beta's 140 net leaves 27.80,
        // but with its shipping Beta is the dearer whole, so only the profit check keeps the item from Acme
        when(supplierRegistry.get("Beta")).thenReturn(supplier("Beta", new ShippingCostPolicy.FlatRate(10000, 30)));
        offers(EAN, offer(EAN, "Acme", 150, 5), offer(EAN, "Beta", 140, 5));
        OrderItem item = item(EAN, 1, 200);

        // when
        fulfilment.run(STORE_ID, List.of(item));

        // then
        assertThat(item.getDeliveryId()).isEqualTo("Beta");
    }

    @Test
    void onlyOfferBelowTheMinProfitLeavesTheItemNew() {
        // given: 184.50 gross leaves 15.50 of the 20 required
        offers(EAN, offer(EAN, "Acme", 150, 5));
        OrderItem item = item(EAN, 1, 200);

        // when
        fulfilment.run(STORE_ID, List.of(item));

        // then
        assertThat(item.isNew()).isTrue();
        assertThat(item.getDeliveryId()).isNull();
        verify(orderItemsRepository, never()).batchSave(any());
    }

    @Test
    void catalogIsNotReadWhenNoItemAwaitsASupplier() {
        // given
        OrderItem assigned = item(EAN, 1, 200);
        assigned.setDeliveryId("Beta");

        // when
        fulfilment.run(STORE_ID, List.of(assigned));

        // then
        verify(catalogRules, never()).forStore(any());
        verify(inventory, never()).withEnabledSuppliersOnly(any(), any());
    }

    @Test
    void suppliersAreNotReadWhenNoCategoryAllocatesAutomatically() {
        // given
        when(thresholds.hasAllocatingCategories()).thenReturn(false);
        OrderItem item = item(EAN, 1, 200);

        // when
        fulfilment.run(STORE_ID, List.of(item));

        // then
        assertThat(item.isNew()).isTrue();
        verify(inventory, never()).withEnabledSuppliersOnly(any(), any());
    }

    @Test
    void itemWithoutAThresholdStaysNew() {
        // given
        when(thresholds.minProfitOf(any())).thenReturn(OptionalInt.empty());
        offers(EAN, offer(EAN, "Acme", 10, 5));
        OrderItem item = item(EAN, 1, 200);

        // when
        fulfilment.run(STORE_ID, List.of(item));

        // then
        assertThat(item.isNew()).isTrue();
        assertThat(item.getDeliveryId()).isNull();
        verify(orderItemsRepository, never()).batchSave(any());
    }

    @Test
    void supplierQuantityIsNotComparedWithTheItemLikeInTheQueueOfOneOrder() {
        // given
        offers(EAN, offer(EAN, "Acme", 100, 10), offer(EAN, "Beta", 90, 2));
        OrderItem item = item(EAN, 5, 200);

        // when
        fulfilment.run(STORE_ID, List.of(item));

        // then
        assertThat(item.getDeliveryId()).isEqualTo("Beta");
        assertThat(item.getQty()).isEqualTo(5);
    }

    @Test
    void itemsWithACountedOfferAreAllocatedWhileTheOthersStayNew() {
        // given
        offers(EAN, offer(EAN, "Acme", 100, 5));
        OrderItem covered = item(EAN, 1, 200);
        OrderItem notOffered = item(OTHER_EAN, 1, 200);

        // when
        fulfilment.run(STORE_ID, List.of(covered, notOffered));

        // then
        assertThat(covered.isInAllocation()).isTrue();
        assertThat(notOffered.isNew()).isTrue();
    }

    @Test
    void shippingDecidesBetweenSuppliersOfTheWholeOrder() {
        // given: Beta is cheaper on the first item, but ordering from it too costs a second shipping
        when(supplierRegistry.get("Acme")).thenReturn(supplier("Acme", new ShippingCostPolicy.FlatRate(10000, 30)));
        when(supplierRegistry.get("Beta")).thenReturn(supplier("Beta", new ShippingCostPolicy.FlatRate(10000, 30)));
        offers(EAN, offer(EAN, "Acme", 100, 5), offer(EAN, "Beta", 95, 5));
        offers(OTHER_EAN, offer(OTHER_EAN, "Acme", 100, 5));
        OrderItem first = item(EAN, 1, 200);
        OrderItem second = item(OTHER_EAN, 1, 200);

        // when
        fulfilment.run(STORE_ID, List.of(first, second));

        // then
        assertThat(List.of(first, second)).extracting(OrderItem::getDeliveryId).containsExactly("Acme", "Acme");
    }

    @Test
    void itemTheCatalogGivesNoMinProfitStaysNewWhileTheOthersAreAllocated() {
        // given
        offers(OTHER_EAN, offer(OTHER_EAN, "Acme", 100, 5));
        OrderItem notIncluded = item(EAN, 1, 200);
        OrderItem included = item(OTHER_EAN, 1, 200);
        when(thresholds.minProfitOf(notIncluded)).thenReturn(OptionalInt.empty());

        // when
        fulfilment.run(STORE_ID, List.of(notIncluded, included));

        // then
        assertThat(notIncluded.isNew()).isTrue();
        assertThat(notIncluded.getDeliveryId()).isNull();
        assertThat(included.isInAllocation()).isTrue();
    }

    @Test
    void itemWithASupplierAssignedByTheOperatorIsLeftAlone() {
        // given
        offers(EAN, offer(EAN, "Acme", 100, 5));
        OrderItem assigned = item(EAN, 1, 200);
        assigned.setDeliveryId("Beta");

        // when
        fulfilment.run(STORE_ID, List.of(assigned));

        // then
        assertThat(assigned.getDeliveryId()).isEqualTo("Beta");
        assertThat(assigned.isNew()).isTrue();
    }

    @Test
    void failedSupplierStepLeavesTheItemsForTheOperator() {
        // given
        when(inventory.withEnabledSuppliersOnly(STORE_ID, SupplierScope.AUTOMATED_ALLOCATION))
                .thenThrow(new IllegalStateException("inventory unavailable"));
        OrderItem item = item(EAN, 1, 200);

        // when
        fulfilment.run(STORE_ID, List.of(item));

        // then
        assertThat(item.isNew()).isTrue();
        verify(orderItemsRepository, never()).batchSave(any());
    }

    private void offers(String ean, InventoryItem... offers) {
        MatchedInventory matched = mock(MatchedInventory.class);
        when(matched.getInventoryItems()).thenReturn(List.of(offers));
        when(supplierView.findByEan(ean)).thenReturn(matched);
    }

    private static InventoryItem offer(String ean, String supplier, double netPrice, int qty) {
        return new InventoryItem(ean, "MFN-" + ean, netPrice, "PLN", qty, 2, supplier, true, true, false);
    }

    private static OrderItem item(String sku, int qty, double price) {
        return new OrderItem(ORDER_ID, "Category", "Product", qty, price, sku, false);
    }

    private static StoreSupplierConnection allocating(String name) {
        StoreSupplierConnection connection = new StoreSupplierConnection(name, ConnectionMode.OWN, false, false);
        connection.setAutomatedOrderAllocation(true);
        return connection;
    }
}
