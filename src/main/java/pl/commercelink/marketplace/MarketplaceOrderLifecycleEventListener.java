package pl.commercelink.marketplace;

import io.awspring.cloud.sqs.annotation.SqsListener;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import pl.commercelink.carriers.CarrierDictionary;
import pl.commercelink.carriers.CarrierTranslator;
import pl.commercelink.documents.Document;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.marketplace.api.InvoiceUpdate;
import pl.commercelink.marketplace.api.MarketplaceProvider;
import pl.commercelink.marketplace.api.ShipmentUpdate;
import pl.commercelink.shipping.ShippingProviders;
import pl.commercelink.orders.*;
import pl.commercelink.stores.MarketplaceIntegration;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import pl.commercelink.stores.IntegrationType;


@Component
@ConditionalOnProperty(name = "application.env", havingValue = "prod", matchIfMissing = false)
@RequiredArgsConstructor
public class MarketplaceOrderLifecycleEventListener {

    private final StoresRepository storesRepository;
    private final OrdersRepository ordersRepository;
    private final MarketplaceProviderFactory providerFactory;
    private final CarrierTranslator carrierTranslator;

    @SqsListener(
            value = "marketplace-order-lifecycle-queue",
            maxConcurrentMessages = "1",
            maxMessagesPerPoll = "1",
            pollTimeoutSeconds = "20"
    )
    public void handleMessage(OrderLifecycleEvent payload) {
        Store store = storesRepository.findById(payload.getStoreId());
        Order order = ordersRepository.findById(payload.getStoreId(), payload.getOrderId());

        // The order may have been hard-deleted (cancel-on-delete) before this runs; in that
        // case marketplace and external id come from the self-describing payload.
        if (order != null && !order.isMarketplaceOrder()) {
            return;
        }

        String marketplace = order != null ? order.getSource().getName() : payload.getMarketplace();
        if (marketplace == null) {
            return;
        }
        String externalOrderId = order != null ? order.getExternalOrderId() : payload.getExternalOrderId();

        MarketplaceIntegration integration = store.getMarketplaceIntegration(marketplace);
        if (integration == null) {
            return;
        }
        // a logged-out integration must fail loud so SQS retries until the store
        // re-authenticates; a silent skip would lose the event permanently
        if (!integration.isLoggedIn()) {
            throw new IllegalStateException("Marketplace integration " + marketplace
                    + " for store " + payload.getStoreId() + " is not authenticated");
        }

        MarketplaceProvider provider = providerFactory.get(store, marketplace);
        if (provider == null) {
            return;
        }

        switch (payload.getType()) {
            case OrderAccepted:
                if (order == null || order.getStatus() == OrderStatus.Cancelled) {
                    break;
                }
                provider.acceptOrder(externalOrderId);
                break;
            case ShipmentCreated:
                if (order == null) {
                    break;
                }
                // a terminal status is persisted before this listener runs; shipping
                // after complete/cancel would regress the marketplace state
                if (order.getStatus().isOneOf(OrderStatus.Completed, OrderStatus.Cancelled)) {
                    break;
                }
                extractShipmentUpdate(order, store, marketplace)
                        .ifPresent(update -> provider.shipOrder(externalOrderId, update));
                break;
            case OrderCancelled:
                provider.cancelOrder(externalOrderId);
                break;
            case OrderCompleted:
                if (order == null || order.getStatus() == OrderStatus.Cancelled) {
                    break;
                }
                provider.completeOrder(externalOrderId);
                break;
            case InvoiceCreated:
                if (order == null) {
                    break;
                }
                extractInvoiceUpdate(order)
                        .ifPresent(update -> provider.updateInvoice(externalOrderId, update));
                break;
            case StatusChange:
                break;
        }
    }

    private Optional<ShipmentUpdate> extractShipmentUpdate(Order order, Store store, String marketplace) {
        List<Shipment> withShippingData = order.getShipments().stream()
                .filter(Shipment::hasShippingData)
                .toList();
        Optional<ShipmentUpdate> tracked = withShippingData.stream()
                .filter(s -> !attachedByMarketplace(s, marketplace))
                .findFirst()
                .map(s -> new ShipmentUpdate(s.getTrackingNo(),
                        marketplaceCarrierCodeFor(s, store, marketplace),
                        s.getCarrier(),
                        s.getTrackingUrl()));

        if (tracked.isPresent()) {
            return tracked;
        }

        // shipments already attached by the marketplace (Wysyłam z Allegro) and collection shipments: no number to
        // send, the order is only marked as sent
        boolean onlyAttachedShipments = !withShippingData.isEmpty();
        boolean hasCollectionShipment = order.getShipments().stream().anyMatch(Shipment::hasCollectionData);
        if (onlyAttachedShipments || hasCollectionShipment) {
            return Optional.of(new ShipmentUpdate(null, null, null, null));
        }

        return Optional.empty();
    }

    private String marketplaceCarrierCodeFor(Shipment shipment, Store store, String marketplace) {
        String integration = shipment.getProvider() != null
                ? shipment.getProvider()
                : store.getConfigurationValue(IntegrationType.SHIPPING_PROVIDER);
        List<String> sources = integration != null
                ? List.of(CarrierDictionary.shippingLabelCarrierCodes(integration), CarrierDictionary.marketplaceOrderCarrierTexts(marketplace))
                : List.of(CarrierDictionary.marketplaceOrderCarrierTexts(marketplace));
        return carrierTranslator.externalTextForShipmentCarrier(CarrierDictionary.marketplaceStatusCarrierCodes(marketplace),
                shipment.getCarrier(), sources)
                .orElse(null);
    }

    // Allegro attaches the waybill of its own shipments; posting it again is refused (422) and duplicates it otherwise
    private static boolean attachedByMarketplace(Shipment shipment, String marketplace) {
        return ShippingProviders.ALLEGRO.equals(shipment.getProvider()) && "Allegro".equalsIgnoreCase(marketplace);
    }

    private Optional<InvoiceUpdate> extractInvoiceUpdate(Order order) {
        // a consumer's invoice is issued after the receipt it belongs to: it is the document this event is about
        return order.getDocuments().stream()
                .filter(Document::hasNumberAndLink)
                .filter(d -> d.getType().isClosingInvoice())
                .min(Comparator.comparing((Document d) -> d.getType() != DocumentType.InvoicePersonal))
                .map(d -> new InvoiceUpdate(d.getNumber(), d.getLink()));
    }
}
