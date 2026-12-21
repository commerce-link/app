package pl.commercelink.baskets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;
import pl.commercelink.checkout.CheckoutError;
import pl.commercelink.checkout.CheckoutException;
import pl.commercelink.checkout.CheckoutRequest;
import pl.commercelink.discounts.DiscountCode;
import pl.commercelink.discounts.DiscountCodeResolver;
import pl.commercelink.discounts.DiscountCodesRepository;
import pl.commercelink.discounts.DiscountService;
import pl.commercelink.discounts.DiscountScope;
import pl.commercelink.discounts.DiscountType;
import pl.commercelink.discounts.Promotion;
import pl.commercelink.discounts.PromotionPicker;
import pl.commercelink.discounts.PromotionsRepository;
import pl.commercelink.discounts.Scopes;
import pl.commercelink.invoicing.InvoicingService;
import pl.commercelink.pim.ScopedPimCatalog;
import pl.commercelink.pricelist.PricelistRepository;
import pl.commercelink.products.information.StorePimAliases;
import pl.commercelink.stores.PaymentIntegration;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BasketsRestApiTest {

    private static final String STORE_ID = "store-1";
    private static final String CODE = "LATO-10";
    private static final String DEFAULT_PROVIDER = "paynow";
    private static final String OTHER_PROVIDER = "przelewy24";

    @Mock
    private StoresRepository storesRepository;
    @Mock
    private BasketsRepository basketsRepository;
    @Mock
    private InvoicingService invoicingService;
    @Mock
    private PricelistRepository pricelistRepository;
    @Mock
    private DiscountCodesRepository discountCodesRepository;
    @Mock
    private PromotionsRepository promotionsRepository;
    @Mock
    private CheckoutRequest req;
    @Mock
    private Store store;
    @Captor
    private ArgumentCaptor<Basket> savedBasket;

    @InjectMocks
    private BasketsRestApi basketsRestApi;

    @BeforeEach
    void setUp() {
        StorePimAliases aliases = new StorePimAliases(ScopedPimCatalog.of());
        ReflectionTestUtils.setField(basketsRestApi, "discountService", new DiscountService(
                new DiscountCodeResolver(discountCodesRepository, aliases), new PromotionPicker(promotionsRepository, aliases),
                discountCodesRepository));
        when(store.getStoreId()).thenReturn(STORE_ID);
        when(store.getDefaultPaymentIntegration()).thenReturn(Optional.of(new PaymentIntegration(DEFAULT_PROVIDER, true)));
        when(storesRepository.findById(STORE_ID)).thenReturn(store);
        when(req.toBasketItems(eq(STORE_ID), eq(pricelistRepository), any())).thenReturn(Collections.emptyList());
    }

    @Test
    @DisplayName("createBasket creates proforma with configured fallback locale instead of JVM default")
    void createBasketCreatesProformaWithConfiguredFallbackLocale() {
        // given
        ReflectionTestUtils.setField(basketsRestApi, "fallbackLocale", Locale.GERMAN);
        when(req.isSendInvoice()).thenReturn(true);
        InvoicingService.OperationResult result = mock(InvoicingService.OperationResult.class);
        when(invoicingService.createProforma(any(Basket.class), any(Locale.class), eq(true))).thenReturn(result);

        // when
        basketsRestApi.createBasket(req, STORE_ID, false);

        // then
        ArgumentCaptor<Locale> localeCaptor = ArgumentCaptor.forClass(Locale.class);
        verify(invoicingService).createProforma(any(Basket.class), localeCaptor.capture(), eq(true));
        assertThat(localeCaptor.getValue()).isEqualTo(Locale.GERMAN);
    }

    @Test
    void basketWithCodeIsSavedDiscountedAndListsBothPrices() {
        // given
        givenItems();
        givenCode(percentageOnAcme());
        when(req.getDiscountCode()).thenReturn(" lato-10 ");

        // when
        CreatedBasketResponse response = basketsRestApi.createBasket(req, STORE_ID, false).getBody();

        // then
        verify(basketsRepository).save(savedBasket.capture());
        assertThat(savedBasket.getValue().getDiscountCode()).isEqualTo(CODE);
        assertThat(savedBasket.getValue().getDiscountAmount()).isEqualTo(100.00);
        assertThat(savedBasket.getValue().getBasketItems()).extracting(BasketItem::getUnitPrice).containsExactly(900.00, 100.00);
        assertThat(response.id()).isEqualTo(savedBasket.getValue().getBasketId());
        assertThat(response.items())
                .extracting(CreatedBasketResponse.Item::itemId, CreatedBasketResponse.Item::catalogId,
                        CreatedBasketResponse.Item::qty, CreatedBasketResponse.Item::unitPrice,
                        CreatedBasketResponse.Item::discountedUnitPrice)
                .containsExactly(tuple("pim-gpu", "catalog-1", 1L, 1000.00, 900.00),
                        tuple("pim-ram", "catalog-1", 2L, 100.00, 100.00));
        assertThat(response.discountCode()).isEqualTo(CODE);
        assertThat(response.discountAmount()).isEqualTo(100.00);
        assertThat(response.totalPrice()).isEqualTo(1200.00);
        assertThat(response.discountedTotalPrice()).isEqualTo(1100.00);
    }

    @Test
    void basketWithoutCodeListsUnchangedPrices() {
        // given
        givenItems();
        when(req.getDiscountCode()).thenReturn("  ");

        // when
        CreatedBasketResponse response = basketsRestApi.createBasket(req, STORE_ID, false).getBody();

        // then
        verify(basketsRepository).save(any(Basket.class));
        verify(discountCodesRepository, never()).find(any(), any());
        assertThat(response.items()).extracting(CreatedBasketResponse.Item::unitPrice, CreatedBasketResponse.Item::discountedUnitPrice)
                .containsExactly(tuple(1000.00, 1000.00), tuple(100.00, 100.00));
        assertThat(response.discountCode()).isNull();
        assertThat(response.discountAmount()).isZero();
        assertThat(response.totalPrice()).isEqualTo(1200.00);
        assertThat(response.discountedTotalPrice()).isEqualTo(1200.00);
    }

    @Test
    void aValidatedBasketWithoutCodeGetsThePromotions() {
        // given
        givenItems();
        Promotion promotion = new Promotion();
        promotion.setActive(true);
        promotion.setType(DiscountType.Percentage);
        promotion.setValue(10);
        promotion.setScope(Scopes.brands("Acme"));
        when(promotionsRepository.findAll(STORE_ID)).thenReturn(List.of(promotion));

        // when
        CreatedBasketResponse response = basketsRestApi.createBasket(req, STORE_ID, true).getBody();

        // then
        assertThat(response.discountCode()).isNull();
        assertThat(response.discountAmount()).isEqualTo(100.00);
        assertThat(response.items()).extracting(CreatedBasketResponse.Item::unitPrice, CreatedBasketResponse.Item::discountedUnitPrice)
                .containsExactly(tuple(1000.00, 900.00), tuple(100.00, 100.00));
        assertThat(response.discountedTotalPrice()).isEqualTo(1100.00);
    }

    @Test
    void amountCodeIsSplitOverEveryUnitAndTheResponseTotalsAddUp() {
        // given
        givenItems();
        DiscountCode code = percentageOnAcme();
        code.setType(DiscountType.Amount);
        code.setValue(100);
        code.setScope(new DiscountScope());
        givenCode(code);
        when(req.getDiscountCode()).thenReturn(CODE);

        // when
        CreatedBasketResponse response = basketsRestApi.createBasket(req, STORE_ID, false).getBody();

        // then
        assertThat(response.items()).extracting(CreatedBasketResponse.Item::unitPrice, CreatedBasketResponse.Item::discountedUnitPrice)
                .containsExactly(tuple(1000.00, 916.66), tuple(100.00, 91.67));
        assertThat(response.discountAmount()).isEqualTo(100.00);
        assertThat(response.totalPrice()).isEqualTo(1200.00);
        assertThat(response.discountedTotalPrice()).isEqualTo(1100.00);
        verify(basketsRepository).save(savedBasket.capture());
        assertThat(savedBasket.getValue().getBasketItems()).extracting(BasketItem::getUnitPrice).containsExactly(916.66, 91.67);
        assertThat(savedBasket.getValue().getDiscountAmount()).isEqualTo(100.00);
    }

    @Test
    void basketWithCodeDoesNotLookAtPromotions() {
        // given
        givenItems();
        givenCode(percentageOnAcme());
        when(req.getDiscountCode()).thenReturn(CODE);

        // when
        CreatedBasketResponse response = basketsRestApi.createBasket(req, STORE_ID, true).getBody();

        // then
        verify(promotionsRepository, never()).findAll(any());
        assertThat(response.discountCode()).isEqualTo(CODE);
    }

    @Test
    void rejectedCodeCreatesNeitherBasketNorProforma() {
        // given
        givenItems();
        when(discountCodesRepository.find(STORE_ID, CODE)).thenReturn(Optional.empty());
        when(req.getDiscountCode()).thenReturn(CODE);
        when(req.isSendInvoice()).thenReturn(true);

        // when / then
        assertThatThrownBy(() -> basketsRestApi.createBasket(req, STORE_ID, false))
                .isInstanceOfSatisfying(CheckoutException.class,
                        e -> assertThat(e.getError()).isEqualTo(CheckoutError.DiscountCodeNotFound));
        verify(basketsRepository, never()).save(any());
        verify(invoicingService, never()).createProforma(any(), any(), anyBoolean());
    }

    @Test
    void codeIsCheckedAgainstTheChosenPaymentOption() {
        // given
        givenItems();
        DiscountCode code = percentageOnAcme();
        code.setPaymentProvider(OTHER_PROVIDER);
        givenCode(code);
        when(req.getDiscountCode()).thenReturn(CODE);
        when(req.getPaymentOptionId()).thenReturn(OTHER_PROVIDER);

        // when
        CreatedBasketResponse response = basketsRestApi.createBasket(req, STORE_ID, false).getBody();

        // then
        assertThat(response.discountCode()).isEqualTo(CODE);
    }

    @Test
    void basketWithoutPaymentOptionChecksTheDefaultGateway() {
        // given
        givenItems();
        DiscountCode code = percentageOnAcme();
        code.setPaymentProvider(OTHER_PROVIDER);
        givenCode(code);
        when(req.getDiscountCode()).thenReturn(CODE);

        // when / then
        assertThatThrownBy(() -> basketsRestApi.createBasket(req, STORE_ID, false))
                .isInstanceOfSatisfying(CheckoutException.class,
                        e -> assertThat(e.getError()).isEqualTo(CheckoutError.DiscountCodePaymentMethodMismatch));
        verify(basketsRepository, never()).save(any());
    }

    @Test
    void proformaIsIssuedForTheDiscountedBasket() {
        // given
        givenItems();
        givenCode(percentageOnAcme());
        when(req.getDiscountCode()).thenReturn(CODE);
        when(req.isSendInvoice()).thenReturn(true);
        InvoicingService.OperationResult result = mock(InvoicingService.OperationResult.class);
        when(result.getInvoiceNo()).thenReturn("PRO/1/10/2026");
        ArgumentCaptor<Basket> invoiced = ArgumentCaptor.forClass(Basket.class);
        when(invoicingService.createProforma(invoiced.capture(), any(Locale.class), eq(true))).thenReturn(result);

        // when
        CreatedBasketResponse response = basketsRestApi.createBasket(req, STORE_ID, false).getBody();

        // then
        assertThat(invoiced.getValue().getTotalPrice()).isEqualTo(1100.00);
        assertThat(response.invoiceNo()).isEqualTo("PRO/1/10/2026");
    }

    @Test
    void aValidatedBasketIsPricedButNeitherSavedNorInvoiced() {
        // given
        givenItems();
        givenCode(percentageOnAcme());
        when(req.getDiscountCode()).thenReturn(CODE);
        when(req.isSendInvoice()).thenReturn(true);

        // when
        CreatedBasketResponse response = basketsRestApi.createBasket(req, STORE_ID, true).getBody();

        // then
        verify(basketsRepository, never()).save(any());
        verify(invoicingService, never()).createProforma(any(), any(), anyBoolean());
        assertThat(response.id()).isNull();
        assertThat(response.invoiceNo()).isNull();
        assertThat(response.discountCode()).isEqualTo(CODE);
        assertThat(response.discountAmount()).isEqualTo(100.00);
        assertThat(response.items()).extracting(CreatedBasketResponse.Item::unitPrice, CreatedBasketResponse.Item::discountedUnitPrice)
                .containsExactly(tuple(1000.00, 900.00), tuple(100.00, 100.00));
        assertThat(response.discountedTotalPrice()).isEqualTo(1100.00);
    }

    @Test
    void aValidatedBasketRejectsACodeAsASavedOneDoes() {
        // given
        givenItems();
        DiscountCode code = percentageOnAcme();
        code.setPaymentProvider(OTHER_PROVIDER);
        givenCode(code);
        when(req.getDiscountCode()).thenReturn(CODE);

        // when / then
        assertThatThrownBy(() -> basketsRestApi.createBasket(req, STORE_ID, true))
                .isInstanceOfSatisfying(CheckoutException.class,
                        e -> assertThat(e.getError()).isEqualTo(CheckoutError.DiscountCodePaymentMethodMismatch));
        verify(basketsRepository, never()).save(any());
    }

    @Test
    void itemsWithZeroOrNegativeQuantityAreLeftOutOfTheBasket() {
        // given
        BasketItem gpu = new BasketItem("pim-gpu", "Karta graficzna", "MFN-GPU", "Karty graficzne", 1000, 0, 1, "catalog-1", 2, false);
        BasketItem ram = new BasketItem("pim-ram", "Pamięć RAM", "MFN-RAM", "Pamięci", 100, 0, -1, "catalog-1", 2, false);
        BasketItem ssd = new BasketItem("pim-ssd", "Dysk SSD", "MFN-SSD", "Dyski", 300, 0, 0, "catalog-1", 2, false);
        when(req.toBasketItems(eq(STORE_ID), eq(pricelistRepository), any())).thenReturn(List.of(gpu, ram, ssd));

        // when
        CreatedBasketResponse response = basketsRestApi.createBasket(req, STORE_ID, false).getBody();

        // then
        verify(basketsRepository).save(savedBasket.capture());
        assertThat(savedBasket.getValue().getBasketItems()).extracting(BasketItem::getId).containsExactly("pim-gpu");
        assertThat(response.items()).extracting(CreatedBasketResponse.Item::itemId).containsExactly("pim-gpu");
        assertThat(response.totalPrice()).isEqualTo(1000.00);
    }

    @Test
    void basketKeepsTheGclidOfTheRequest() {
        // given
        givenItems();
        when(req.getGclid()).thenReturn("Cj0KCQiA-gclid");

        // when
        basketsRestApi.createBasket(req, STORE_ID, false);

        // then
        verify(basketsRepository).save(savedBasket.capture());
        assertThat(savedBasket.getValue().getGclid()).isEqualTo("Cj0KCQiA-gclid");
    }

    @Test
    void responseJsonKeepsIdAndInvoiceNoAndListsPrices() throws Exception {
        // given
        givenItems();
        givenCode(percentageOnAcme());
        when(req.getDiscountCode()).thenReturn(CODE);
        CreatedBasketResponse response = basketsRestApi.createBasket(req, STORE_ID, false).getBody();

        // when
        JsonNode json = new ObjectMapper().valueToTree(response);

        // then
        assertThat(json.fieldNames()).toIterable().containsExactlyInAnyOrder("id", "invoiceNo", "items", "discountCode",
                "discountAmount", "totalPrice", "discountedTotalPrice");
        assertThat(json.get("items").get(0).fieldNames()).toIterable()
                .containsExactlyInAnyOrder("itemId", "catalogId", "qty", "unitPrice", "discountedUnitPrice");
        assertThat(json.get("items").get(0).get("discountedUnitPrice").asDouble()).isEqualTo(900.00);
    }

    private void givenItems() {
        BasketItem gpu = new BasketItem("pim-gpu", "Karta graficzna", "MFN-GPU", "Karty graficzne", 1000, 0, 1, "catalog-1", 2, false);
        gpu.setBrand("Acme");
        BasketItem ram = new BasketItem("pim-ram", "Pamięć RAM", "MFN-RAM", "Pamięci", 100, 0, 2, "catalog-1", 2, false);
        ram.setBrand("Globex");
        when(req.toBasketItems(eq(STORE_ID), eq(pricelistRepository), any())).thenReturn(List.of(gpu, ram));
    }

    private void givenCode(DiscountCode code) {
        when(discountCodesRepository.find(STORE_ID, CODE)).thenReturn(Optional.of(code));
    }

    private static DiscountCode percentageOnAcme() {
        DiscountCode code = new DiscountCode();
        code.setStoreId(STORE_ID);
        code.setCode(CODE);
        code.setName("Kampania letnia");
        code.setActive(true);
        code.setType(DiscountType.Percentage);
        code.setValue(10);
        code.setScope(Scopes.brands("Acme"));
        return code;
    }
}
