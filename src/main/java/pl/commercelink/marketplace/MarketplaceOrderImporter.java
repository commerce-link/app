package pl.commercelink.marketplace;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import pl.commercelink.baskets.Basket;
import pl.commercelink.baskets.BasketItem;
import pl.commercelink.carriers.CarrierDictionary;
import pl.commercelink.carriers.CarrierTranslator;
import pl.commercelink.marketplace.api.MarketplaceCustomer;
import pl.commercelink.marketplace.api.MarketplaceOrder;
import pl.commercelink.marketplace.api.MarketplaceProduct;
import pl.commercelink.marketplace.api.PickupPoint;
import pl.commercelink.externaloffers.ExternalOfferResolver;
import pl.commercelink.externaloffers.ResolvedOffer;
import pl.commercelink.orders.*;
import pl.commercelink.payments.api.PaymentSource;
import pl.commercelink.taxonomy.Categories;
import pl.commercelink.starter.util.CountryCodeConverter;
import pl.commercelink.stores.MarketplaceIntegration;
import pl.commercelink.stores.Store;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class MarketplaceOrderImporter {

    @Autowired
    private ExternalOfferResolver offerResolver;

    @Autowired
    private OrdersManager ordersManager;

    @Autowired
    private CarrierTranslator carrierTranslator;

    /**
     * Imports one fetch of a marketplace's orders in one {@link ExternalOfferResolver.StoreOffers} scope, not one per
     * order: what the scope reads (the store's catalog list, at most twice, and the taxonomy category of each EAN) is
     * read for the whole fetch, since repeating it for every new order of a backlog could outlast the queue message.
     *
     * @return how many orders were new and saved
     */
    public int importOrders(Store store, String marketplaceName, List<MarketplaceOrder> marketplaceOrders) {
        ExternalOfferResolver.StoreOffers offers = offerResolver.forStore(store.getStoreId());
        int imported = 0;
        for (MarketplaceOrder marketplaceOrder : marketplaceOrders) {
            if (importOrder(store, marketplaceName, marketplaceOrder, offers)) {
                imported++;
            }
        }
        return imported;
    }

    /** @return false when the marketplace order is already in the store and nothing was saved. */
    public boolean importOrder(Store store, String marketplaceName, MarketplaceOrder marketplaceOrder) {
        return importOrder(store, marketplaceName, marketplaceOrder, offerResolver.forStore(store.getStoreId()));
    }

    private boolean importOrder(Store store, String marketplaceName, MarketplaceOrder marketplaceOrder,
                                ExternalOfferResolver.StoreOffers offers) {
        // every poll fetches orders already imported; resolving their lines would read the catalogs for nothing.
        // saveWithFulfilment checks again, against an import running at the same time.
        if (ordersManager.isAlreadyImported(store.getStoreId(), marketplaceOrder.externalOrderId())) {
            return false;
        }
        MarketplaceCustomer customer = marketplaceOrder.customer();
        BillingDetails billingDetails = toBillingDetails(customer);
        ShippingDetails shippingDetails = toShippingDetails(customer);

        BigDecimal commission = BigDecimal.ZERO;
        List<BasketItem> basketItems = new ArrayList<>();
        // Basket.setBasketItems strips the spaces of the sku; the marketplace key must stay raw,
        // so it is captured here, before the basket is built, and keyed by the basket item id.
        Map<String, String> rawKeysByBasketItemId = new HashMap<>();
        Map<String, ResolvedLine> resolvedByBasketItemId = new HashMap<>();

        for (MarketplaceProduct product : marketplaceOrder.products()) {
            commission = commission.add(product.commission());

            String basketItemId = UUID.randomUUID().toString();
            rawKeysByBasketItemId.put(basketItemId, product.manufacturerCode());

            String sellerOfferKey = StringUtils.trimToNull(product.sellerOfferKey());
            Optional<ResolvedOffer> resolved = offers.resolve(marketplaceName, sellerOfferKey);
            resolvedByBasketItemId.put(basketItemId, new ResolvedLine(sellerOfferKey, resolved.orElse(null)));

            basketItems.add(new BasketItem(
                    basketItemId,
                    product.name(),
                    resolved.map(ResolvedOffer::sku).orElse(product.manufacturerCode()),
                    resolved.map(ResolvedOffer::category).orElse(Categories.UNCATEGORIZED),
                    product.priceGross().doubleValue(),
                    0,
                    product.quantity(),
                    null,
                    1,
                    false
            ));
        }

        basketItems.add(BasketItem.shipping(marketplaceOrder.shipping().cost().doubleValue()));

        Basket basket = Basket.builder(store)
                .withSource(new OrderSource(marketplaceName, OrderSourceType.Marketplace))
                .withBillingDetails(billingDetails)
                .withShippingDetails(shippingDetails)
                .withBasketItems(basketItems)
                .build();

        PaymentSource paymentSource = resolvePaymentSource(marketplaceOrder.paymentType());
        Payment payment = new Payment(
                marketplaceOrder.paymentTransactionId(),
                "",
                paymentSource,
                isPaidOnImport(store, marketplaceName, paymentSource) ? basket.getTotalPrice() : 0,
                commission.doubleValue()
        );

        Order.Builder orderBuilder = new Order.Builder(store, basket)
                .withExternalOrderId(marketplaceOrder.externalOrderId())
                .withExternalSupplierId(marketplaceOrder.externalSupplierId())
                .withPayment(payment)
                .withDeliveryCarrier(carrierFor(marketplaceName, marketplaceOrder.shipping().carrier()))
                .withPreferredShippingAt(marketplaceOrder.shipping().estimatedShippingAt());

        String collectionPointCode = toCollectionPointCode(marketplaceOrder.shipping().pickupPoint());
        if (collectionPointCode != null) {
            orderBuilder.withCollectionPointCode(collectionPointCode).withShipmentType(ShipmentType.PickupPoint);
        }

        Order order = orderBuilder.build();

        List<OrderItem> orderItems = basket.getBasketItems().stream()
                .map(i -> {
                    OrderItem orderItem = OrderItem.fromBasketItem(order.getOrderId(), i);
                    if (!i.isService()) {
                        orderItem.setExternalItemId(rawKeysByBasketItemId.get(i.getId()));
                        ResolvedLine line = resolvedByBasketItemId.get(i.getId());
                        orderItem.setExternalOfferKey(line.sellerOfferKey());
                        // the same fill as "Link to product", so both give a resolved line the same codes
                        if (line.offer() != null) {
                            line.offer().fill(orderItem);
                        }
                    }
                    return orderItem;
                })
                .collect(Collectors.toList());

        return ordersManager.saveWithFulfilment(order, orderItems);
    }

    private static boolean isPaidOnImport(Store store, String marketplaceName, PaymentSource paymentSource) {
        // cash on delivery is collected by the courier: the label takes its amount from what the order still owes
        if (paymentSource == PaymentSource.CashOnDelivery) {
            return false;
        }
        MarketplaceIntegration integration = store.getMarketplaceIntegration(marketplaceName);
        return integration != null && integration.isOrdersPaidOnImport();
    }

    String carrierFor(String marketplaceName, String orderCarrierText) {
        return carrierTranslator.carrierFor(CarrierDictionary.marketplaceOrderCarrierTexts(marketplaceName), orderCarrierText);
    }

    static String toCollectionPointCode(PickupPoint pickupPoint) {
        return pickupPoint != null ? StringUtils.trimToNull(pickupPoint.code()) : null;
    }

    BillingDetails toBillingDetails(MarketplaceCustomer customer) {
        BillingDetails billing = new BillingDetails();
        MarketplaceCustomer.Address address = customer.billingAddress();

        if (customer.customerType() == MarketplaceCustomer.CustomerType.COMPANY) {
            billing.setCompanyName(address.name());
            billing.setTaxId(customer.taxId());
        } else {
            String fullName = StringUtils.defaultString(StringUtils.normalizeSpace(address.name()));
            billing.setName(StringUtils.substringBeforeLast(fullName, " "));
            billing.setSurname(StringUtils.substringAfterLast(fullName, " "));
        }

        billing.setEmail(customer.email());
        billing.setPhone(address.phone());
        billing.setStreetAndNumber(address.street());
        billing.setPostalCode(address.postalCode());
        billing.setCity(address.city());
        billing.setCountry(CountryCodeConverter.getCountryCode(address.country()));

        return billing;
    }

    ShippingDetails toShippingDetails(MarketplaceCustomer customer) {
        ShippingDetails shipping = new ShippingDetails();
        MarketplaceCustomer.Address address = customer.shippingAddress();

        String fullName = StringUtils.defaultString(StringUtils.normalizeSpace(address.name()));
        shipping.setName(StringUtils.substringBeforeLast(fullName, " "));
        shipping.setSurname(StringUtils.substringAfterLast(fullName, " "));
        // the company line typed for this address (a company or a courier hint such as a building's name); a marketplace
        // that sends none per address leaves the invoice company, as before
        shipping.setCompanyName(StringUtils.isNotBlank(address.company()) ? address.company() : customer.company());
        shipping.setEmail(customer.email());
        shipping.setPhone(address.phone());
        shipping.setStreetAndNumber(address.street());
        shipping.setPostalCode(address.postalCode());
        shipping.setCity(address.city());
        shipping.setCountry(CountryCodeConverter.getCountryCode(address.country()));

        return shipping;
    }

    private record ResolvedLine(String sellerOfferKey, ResolvedOffer offer) {
    }

    private PaymentSource resolvePaymentSource(String paymentType) {
        try {
            return PaymentSource.valueOf(paymentType);
        } catch (IllegalArgumentException e) {
            return PaymentSource.BankTransfer;
        }
    }
}
