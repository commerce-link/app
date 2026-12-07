package pl.commercelink.checkout;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import pl.commercelink.baskets.Basket;
import pl.commercelink.baskets.BasketItem;
import pl.commercelink.baskets.BasketType;
import pl.commercelink.baskets.BasketsRepository;
import pl.commercelink.discounts.DiscountService;
import pl.commercelink.orders.BillingDetails;
import pl.commercelink.orders.ShippingDetails;
import pl.commercelink.payments.PaymentProviderFactory;
import pl.commercelink.payments.api.PaymentLink;
import pl.commercelink.payments.api.PaymentProvider;
import pl.commercelink.payments.api.PaymentSource;
import pl.commercelink.pim.ScopedPimCatalog;
import pl.commercelink.pricelist.AvailabilityAndPrice;
import pl.commercelink.pricelist.Pricelist;
import pl.commercelink.pricelist.PricelistRepository;
import pl.commercelink.products.ProductCatalog;
import pl.commercelink.products.ProductCatalogRepository;
import pl.commercelink.products.information.StorePimAliases;
import pl.commercelink.stores.CheckoutConfiguration;
import pl.commercelink.stores.FulfilmentConfiguration;
import pl.commercelink.stores.InvoicingConfiguration;
import pl.commercelink.stores.PaymentIntegration;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;

import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CheckoutPaymentSourceTest {

    private static final String STORE_ID = "store-1";
    private static final String CATALOG_ID = "catalog-1";
    private static final String PRICELIST_ID = "pricelist-1";
    private static final String BASKET_ID = "basket-1";
    private static final String GATEWAY = "paynow";
    private static final String INSTALLMENTS = "santander-eraty";

    @Mock private StoresRepository storesRepository;
    @Mock private BasketsRepository basketsRepository;
    @Mock private PricelistRepository pricelistRepository;
    @Mock private ProductCatalogRepository productCatalogRepository;
    @Mock private PaymentProviderFactory paymentProviderFactory;
    @Mock private PaymentProvider paymentProvider;
    @Mock private DiscountService discountService;
    @Captor private ArgumentCaptor<Basket> savedBasket;

    private Checkout checkout;

    @BeforeEach
    void setUp() {
        checkout = new Checkout(storesRepository, basketsRepository, pricelistRepository, productCatalogRepository,
                paymentProviderFactory, discountService, new StorePimAliases(ScopedPimCatalog.of()), "https://app.example");

        Store store = new Store();
        store.setStoreId(STORE_ID);
        store.setName("Nova Tech");
        store.setCheckoutConfiguration(new CheckoutConfiguration());
        store.setInvoicingConfiguration(new InvoicingConfiguration());
        store.setFulfilmentConfiguration(new FulfilmentConfiguration());
        store.setPayments(List.of(new PaymentIntegration(GATEWAY, true), new PaymentIntegration(INSTALLMENTS, false)));
        when(storesRepository.findById(STORE_ID)).thenReturn(store);

        when(productCatalogRepository.findById(STORE_ID, CATALOG_ID)).thenReturn(new ProductCatalog(STORE_ID, CATALOG_ID));
        when(pricelistRepository.findTopNPricelist(STORE_ID, CATALOG_ID, 1))
                .thenReturn(List.of(new Pricelist(PRICELIST_ID, "2026-10-24")));
        when(pricelistRepository.find(STORE_ID, CATALOG_ID, PRICELIST_ID)).thenReturn(new Pricelist(PRICELIST_ID, List.of(
                new AvailabilityAndPrice("pim-gpu", "5901234123457", "MFN-1", "Acme", "", "Karta graficzna",
                        "Karty graficzne", 1000, 5, 2, 1000, false))));

        when(paymentProviderFactory.get(any(), any())).thenReturn(paymentProvider);
    }

    @Test
    void newBasketKeepsThePaymentSourceOfItsPaymentLink() {
        // given
        givenLinkPaidBy(PaymentSource.Installments);

        // when
        checkout.create(STORE_ID, request(INSTALLMENTS));

        // then
        verify(basketsRepository, times(2)).save(savedBasket.capture());
        assertThat(savedBasket.getValue().getPaymentSource()).isEqualTo(PaymentSource.Installments);
    }

    @Test
    void linkThatNamesNoPaymentSourceIsAnOnlinePayment() {
        // given
        when(paymentProvider.createPaymentLink(any())).thenReturn(new PaymentLink("https://pay.example/1", "GET", Map.of()));

        // when
        checkout.create(STORE_ID, request(null));

        // then
        verify(basketsRepository, times(2)).save(savedBasket.capture());
        assertThat(savedBasket.getValue().getPaymentSource()).isEqualTo(PaymentSource.OnlinePayment);
    }

    @Test
    void payingForAnOfferStoresThePaymentSourceOfItsPaymentLink() {
        // given
        Basket offer = offer(null);
        givenLinkPaidBy(PaymentSource.Installments);

        // when
        checkout.create(STORE_ID, BASKET_ID, INSTALLMENTS);

        // then
        verify(basketsRepository).save(offer);
        assertThat(offer.getPaymentSource()).isEqualTo(PaymentSource.Installments);
    }

    @Test
    void payingForAnOfferAnotherWayReplacesItsPaymentSource() {
        // given
        Basket offer = offer(PaymentSource.Installments);
        givenLinkPaidBy(PaymentSource.OnlinePayment);

        // when
        checkout.create(STORE_ID, BASKET_ID, GATEWAY);

        // then
        verify(basketsRepository).save(offer);
        assertThat(offer.getPaymentSource()).isEqualTo(PaymentSource.OnlinePayment);
    }

    @Test
    void offerWhoseGatewayRefusedThePaymentKeepsItsPaymentSource() {
        // given
        Basket offer = offer(null);
        when(paymentProvider.createPaymentLink(any())).thenThrow(new IllegalStateException("gateway down"));

        // when / then
        assertThatThrownBy(() -> checkout.create(STORE_ID, BASKET_ID, INSTALLMENTS)).isInstanceOf(CheckoutException.class);
        verify(basketsRepository, never()).save(any());
        assertThat(offer.getPaymentSource()).isNull();
    }

    private void givenLinkPaidBy(PaymentSource paymentSource) {
        when(paymentProvider.createPaymentLink(any()))
                .thenReturn(new PaymentLink("https://pay.example/1", "GET", Map.of(), paymentSource));
    }

    private Basket offer(PaymentSource paymentSource) {
        BasketItem item = new BasketItem();
        item.setName("Karta graficzna");
        item.setQty(1);
        item.setUnitPrice(1000.0);
        BillingDetails billingDetails = new BillingDetails();
        billingDetails.setEmail("jan@example.com");
        Basket offer = new Basket.Builder(STORE_ID)
                .withBasketId(BASKET_ID)
                .withType(BasketType.Offer)
                .withBillingDetails(billingDetails)
                .withShippingDetails(new ShippingDetails())
                .build();
        offer.setPaymentSource(paymentSource);
        offer.setBasketItems(new LinkedList<>(List.of(item)));
        when(basketsRepository.findById(STORE_ID, BASKET_ID)).thenReturn(Optional.of(offer));
        return offer;
    }

    private static CheckoutRequest request(String paymentOptionId) {
        Map<String, Object> body = new HashMap<>();
        body.put("items", List.of(Map.of("itemId", "pim-gpu", "qty", 1, "listed", true,
                "catalogId", CATALOG_ID, "pricelistId", PRICELIST_ID)));
        body.put("billingDetails", Map.of("name", "Jan Kowalski", "streetAndNumber", "Zakopiańska 58", "postalCode", "30-418",
                "city", "Kraków", "country", "PL", "email", "jan@example.com"));
        body.put("shippingDetails", Map.of("name", "Jan", "surname", "Kowalski", "streetAndNumber", "Zakopiańska 58",
                "postalCode", "30-418", "city", "Kraków", "country", "PL", "email", "jan@example.com", "phone", "500600700"));
        if (paymentOptionId != null) {
            body.put("paymentOptionId", paymentOptionId);
        }
        return new ObjectMapper().convertValue(body, CheckoutRequest.class);
    }
}
