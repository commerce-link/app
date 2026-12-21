package pl.commercelink.warehouse.builtin;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.MessageSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.ui.ConcurrentModel;
import org.springframework.ui.Model;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import pl.commercelink.inventory.deliveries.DeliveredPredicate;
import pl.commercelink.inventory.supplier.InventoryItem;
import pl.commercelink.inventory.supplier.SupplierLabels;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.orders.fulfilment.FulfilmentAllocation;
import pl.commercelink.orders.fulfilment.FulfilmentForm;
import pl.commercelink.orders.fulfilment.FulfilmentGroup;
import pl.commercelink.orders.fulfilment.FulfilmentSource;
import pl.commercelink.orders.fulfilment.ManualWarehouseFulfilment;
import pl.commercelink.starter.security.CustomSecurityContext;
import pl.commercelink.stores.StoresRepository;
import pl.commercelink.warehouse.RestockScope;
import pl.commercelink.warehouse.RestockSuggestion;
import pl.commercelink.warehouse.RestockSuggestionService;
import pl.commercelink.warehouse.StockProductLevel;
import pl.commercelink.web.fulfilment.FulfilmentSelectPageFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WarehouseControllerTest {

    private static final String STORE_ID = "store-1";

    @Mock
    private WarehouseRepository warehouseRepository;
    @Mock
    private StoresRepository storesRepository;
    @Mock
    private ManualWarehouseFulfilment manualWarehouseFulfilment;
    @Mock
    private RestockSuggestionService restockSuggestionService;
    @Mock
    private WarehouseGoodsOutService warehouseGoodsOutService;
    @Mock
    private DeliveredPredicate deliveredPredicate;
    @Mock
    private WarehouseGoodsInService warehouseGoodsInService;
    @Mock
    private WarehouseInternalIssueService warehouseInternalIssueService;
    @Mock
    private WarehouseInternalReservationService warehouseInternalReservationService;
    @Mock
    private WarehouseAllocationsManager warehouseAllocationsManager;
    @Mock
    private SupplierLabels supplierLabels;

    @Mock
    private FulfilmentSelectPageFactory fulfilmentSelectPageFactory;
    @Mock
    private MessageSource messageSource;

    @InjectMocks
    private WarehouseController warehouseController;

    @Test
    @DisplayName("restock exposes supplierLabels so fulfilment.html can resolve connection labels")
    void restockExposesSupplierLabelsForTheFulfilmentScreen() {
        // given
        try (MockedStatic<CustomSecurityContext> security = mockStatic(CustomSecurityContext.class)) {
            security.when(CustomSecurityContext::getStoreId).thenReturn(STORE_ID);

            when(restockSuggestionService.suggestForRestock(eq(STORE_ID), anyString(), isNull(),
                    eq(RestockScope.WholeCatalog), eq(false), isNull()))
                    .thenReturn(Collections.emptyList());
            when(manualWarehouseFulfilment.init(eq(STORE_ID), anyList())).thenReturn(new FulfilmentForm());
            var labels = new SupplierLabels(mock(StoresRepository.class)).forStore(null);
            when(supplierLabels.forStoreId(STORE_ID)).thenReturn(labels);

            Model model = new ConcurrentModel();

            // when
            String view = warehouseController.restock("catalog-1", null, RestockScope.WholeCatalog, null, false, model, Locale.ENGLISH, new MockHttpServletResponse());

            // then
            assertThat(view).isEqualTo("fulfilment");
            assertThat(model.getAttribute("supplierLabels")).isSameAs(labels);
            verify(fulfilmentSelectPageFactory).forRestock(any(), eq(labels), eq(false), any());
        }
    }

    @Test
    void restockSuggestionGoesToTheFulfilmentScreenWithTheEanOfItsOffer() {
        // given
        try (MockedStatic<CustomSecurityContext> security = mockStatic(CustomSecurityContext.class)) {
            security.when(CustomSecurityContext::getStoreId).thenReturn(STORE_ID);
            StockProductLevel level = new StockProductLevel("GPU", null, null, "MFN-1", "RTX 5070", 0, 0, 1);
            InventoryItem offer = new InventoryItem("5901234123457", "MFN-1", 1000.0, "PLN", 5, 1, "Action");
            when(restockSuggestionService.suggestForRestock(eq(STORE_ID), eq("catalog-1"), isNull(),
                    eq(RestockScope.WholeCatalog), eq(false), isNull()))
                    .thenReturn(List.of(new RestockSuggestion(level, offer, null, List.of())));
            when(manualWarehouseFulfilment.init(eq(STORE_ID), anyList())).thenReturn(new FulfilmentForm());
            when(supplierLabels.forStoreId(STORE_ID)).thenReturn(new SupplierLabels(mock(StoresRepository.class)).forStore(null));

            // when
            warehouseController.restock("catalog-1", null, RestockScope.WholeCatalog, null, false,
                    new ConcurrentModel(), Locale.ENGLISH, new MockHttpServletResponse());

            // then
            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<OrderItem>> items = ArgumentCaptor.forClass(List.class);
            verify(manualWarehouseFulfilment).init(eq(STORE_ID), items.capture());
            assertThat(items.getValue()).extracting(OrderItem::getSku).containsExactly("5901234123457");
        }
    }

    @Test
    void savingARestockAlwaysReturnsToTheWarehouseWhateverTheFormSays() {
        // given
        try (MockedStatic<CustomSecurityContext> security = mockStatic(CustomSecurityContext.class)) {
            security.when(CustomSecurityContext::getStoreId).thenReturn(STORE_ID);
            FulfilmentForm form = restockOf(3);
            form.setRedirectUrl("redirect:https://evil.example");
            when(manualWarehouseFulfilment.accept(STORE_ID, form)).thenReturn(List.of(allocated(3)));
            when(messageSource.getMessage(eq("warehouse.restock.done"), any(Object[].class), eq(Locale.ENGLISH))).thenReturn("done");
            RedirectAttributesModelMap ra = new RedirectAttributesModelMap();

            // when
            String view = warehouseController.handleFulfilment(form, Locale.ENGLISH, ra);

            // then
            assertThat(view).isEqualTo("redirect:/dashboard/warehouse?statuses=Allocation");
            assertThat(ra.getFlashAttributes().get("settingsSavedMessage")).isEqualTo("done");
        }
    }

    @Test
    void restockMessageCountsAllocatedItemsAndTheirPieces() {
        // given
        try (MockedStatic<CustomSecurityContext> security = mockStatic(CustomSecurityContext.class)) {
            security.when(CustomSecurityContext::getStoreId).thenReturn(STORE_ID);
            FulfilmentForm form = restockOf(3);
            WarehouseItem withoutCodes = new WarehouseItem(STORE_ID, "Elko", "Memory", "RAM", "5901234123457", null, 100, 4);
            when(manualWarehouseFulfilment.accept(STORE_ID, form)).thenReturn(List.of(allocated(3), allocated(7), withoutCodes));

            // when
            warehouseController.handleFulfilment(form, Locale.ENGLISH, new RedirectAttributesModelMap());

            // then
            verify(messageSource).getMessage("warehouse.restock.done.partial", new Object[]{2, 10, 1}, Locale.ENGLISH);
        }
    }

    @Test
    void restockWithAQuantityBelowOneSavesNothing() {
        // given
        try (MockedStatic<CustomSecurityContext> security = mockStatic(CustomSecurityContext.class)) {
            security.when(CustomSecurityContext::getStoreId).thenReturn(STORE_ID);
            FulfilmentForm form = restockOf(0);
            when(messageSource.getMessage(eq("warehouse.restock.error.qty"), any(Object[].class), eq(Locale.ENGLISH))).thenReturn("refused");
            RedirectAttributesModelMap ra = new RedirectAttributesModelMap();

            // when
            String view = warehouseController.handleFulfilment(form, Locale.ENGLISH, ra);

            // then
            assertThat(view).isEqualTo("redirect:/dashboard/warehouse");
            assertThat(ra.getFlashAttributes().get("settingsErrorMessage")).isEqualTo("refused");
            verify(manualWarehouseFulfilment, never()).accept(any(), any());
        }
    }

    @Test
    void restockWithoutAnAcceptedOfferSavesNothing() {
        // given
        try (MockedStatic<CustomSecurityContext> security = mockStatic(CustomSecurityContext.class)) {
            security.when(CustomSecurityContext::getStoreId).thenReturn(STORE_ID);
            when(messageSource.getMessage(eq("warehouse.restock.error.empty"), any(Object[].class), eq(Locale.ENGLISH))).thenReturn("refused");
            RedirectAttributesModelMap ra = new RedirectAttributesModelMap();

            // when
            String view = warehouseController.handleFulfilment(new FulfilmentForm(), Locale.ENGLISH, ra);

            // then
            assertThat(view).isEqualTo("redirect:/dashboard/warehouse");
            assertThat(ra.getFlashAttributes().get("settingsErrorMessage")).isEqualTo("refused");
            verify(manualWarehouseFulfilment, never()).accept(any(), any());
        }
    }

    private static FulfilmentForm restockOf(int qty) {
        OrderItem wanted = new OrderItem(null, "Memory", "RAM", qty, 100, "5901234123457", false);
        FulfilmentSource source = new FulfilmentSource(wanted, new InventoryItem("5901234123457", "RAM-1", 80.0, "PLN", 2, 1, "Elko"));
        FulfilmentGroup group = new FulfilmentGroup(source, List.of(new FulfilmentAllocation(wanted)), true);
        return new FulfilmentForm("warehouse", null, new ArrayList<>(List.of(group)));
    }

    private static WarehouseItem allocated(int qty) {
        WarehouseItem item = new WarehouseItem(STORE_ID, "Elko", "Memory", "RAM", "5901234123457", "RAM-1", 80, qty);
        item.markAsInAllocation();
        return item;
    }
}
