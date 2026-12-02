package pl.commercelink.baskets;

import com.amazonaws.services.dynamodbv2.datamodeling.*;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;
import pl.commercelink.orders.BillingDetails;
import pl.commercelink.orders.OrderSource;
import pl.commercelink.orders.PositionGroup;
import pl.commercelink.orders.ShippingDetails;
import pl.commercelink.orders.fulfilment.FulfilmentType;
import pl.commercelink.payments.api.PaymentSource;
import pl.commercelink.starter.dynamodb.DynamoDbLocalDateTimeConverter;
import pl.commercelink.starter.util.ConversionUtil;
import pl.commercelink.stores.DeliveryOption;
import pl.commercelink.stores.Store;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.apache.commons.lang3.StringUtils.isBlank;

@DynamoDBTable(tableName = "Baskets")
public class Basket {

    private static final LocalDateTime CLIENT_OFFER_URL_SINCE = LocalDate.of(2026, 9, 10).atStartOfDay();

    @DynamoDBHashKey(attributeName = "storeId")
    @DynamoDBIndexHashKey(globalSecondaryIndexNames = "BasketCreatedAtIndex", attributeName = "storeId")
    private String storeId;
    @DynamoDBRangeKey(attributeName = "basketId")
    private String basketId;
    @DynamoDBAttribute(attributeName = "type")
    @DynamoDBTypeConvertedEnum
    private BasketType type = BasketType.Basket;
    @DynamoDBAttribute(attributeName = "name")
    private String name;
    @DynamoDBAttribute(attributeName = "affiliateId")
    private String affiliateId ;
    @DynamoDBAttribute(attributeName = "gclid")
    private String gclid;
    @DynamoDBAttribute(attributeName = "source")
    private OrderSource source;
    @DynamoDBAttribute(attributeName = "basketItems")
    private List<BasketItem> basketItems = new LinkedList<>();
    @DynamoDBAttribute(attributeName = "createdAt")
    @DynamoDBIndexRangeKey(globalSecondaryIndexName = "BasketCreatedAtIndex", attributeName = "createdAt")
    @DynamoDBTypeConverted(converter = DynamoDbLocalDateTimeConverter.class)
    private LocalDateTime createdAt;
    @DynamoDBAttribute(attributeName = "expiresAt")
    @DynamoDBTypeConverted(converter = DynamoDbLocalDateTimeConverter.class)
    private LocalDateTime expiresAt;
    @DynamoDBAttribute(attributeName = "contactDetails")
    private ContactDetails contactDetails;
    @DynamoDBAttribute(attributeName = "billingDetails")
    private BillingDetails billingDetails;
    @DynamoDBAttribute(attributeName = "shippingDetails")
    private ShippingDetails shippingDetails;
    @DynamoDBAttribute(attributeName = "fulfilmentType")
    @DynamoDBTypeConvertedEnum
    private FulfilmentType fulfilmentType = FulfilmentType.WarehouseFulfilment;
    @DynamoDBAttribute(attributeName = "showPrices")
    private boolean showPrices;

    @DynamoDBAttribute(attributeName = "comment")
    private String comment;

    @DynamoDBAttribute(attributeName = "deliveryOptionId")
    private String deliveryOptionId;
    @DynamoDBAttribute(attributeName = "discountCode")
    private String discountCode;
    @DynamoDBAttribute(attributeName = "discountAmount")
    private double discountAmount;
    @DynamoDBAttribute(attributeName = "paymentSource")
    @DynamoDBTypeConvertedEnum
    @Getter
    @Setter
    private PaymentSource paymentSource;
    @DynamoDBVersionAttribute
    private Long version;

    public Basket() {
    }

    private Basket(String storeId) {
        this.storeId = storeId;
        this.basketId = UUID.randomUUID().toString();
        this.createdAt = LocalDateTime.now();
        this.expiresAt = LocalDateTime.now().plusDays(3).with(LocalTime.of(23, 59));
    }

    public String getStoreId() {
        return storeId;
    }

    public void setStoreId(String storeId) {
        this.storeId = storeId;
    }

    public String getBasketId() {
        return basketId;
    }

    public void setBasketId(String basketId) {
        this.basketId = basketId;
    }

    public BasketType getType() { return type; }

    @DynamoDBIgnore
    public boolean hasType(BasketType type) { return this.type == type; }

    public void setType(BasketType type) { this.type = type; }

    public String getName() { return name; }

    public void setName(String name) { this.name = name; }

    public List<BasketItem> getBasketItems() {
        return basketItems;
    }

    @DynamoDBIgnore
    public List<BasketItem> getBasketItemsForProducts() {
        return getEffectiveBasketItems().stream().filter(BasketItem::isProduct).collect(Collectors.toList());
    }

    @DynamoDBIgnore
    public List<BasketItem> getBasketItemsForServices() {
        return getEffectiveBasketItems().stream().filter(BasketItem::isService).collect(Collectors.toList());
    }

    @DynamoDBIgnore
    public List<BasketItem> getEffectiveBasketItems() {
        Set<String> resolvedGroups = new HashSet<>();
        List<BasketItem> effective = new LinkedList<>();
        for (BasketItem item : basketItems) {
            if (!item.isInVariantGroup()) {
                effective.add(item);
            } else if (resolvedGroups.add(item.getVariantGroupId())) {
                effective.add(chosenVariant(item.getVariantGroupId()));
            }
        }
        return effective;
    }

    @DynamoDBIgnore
    public List<BasketItem> getVariantGroup(String groupId) {
        return basketItems.stream().filter(i -> i.isInVariantGroup(groupId)).toList();
    }

    @DynamoDBIgnore
    public boolean hasVariantGroups() {
        return basketItems.stream().anyMatch(BasketItem::isInVariantGroup);
    }

    private BasketItem chosenVariant(String groupId) {
        List<BasketItem> group = getVariantGroup(groupId);
        return group.stream().filter(BasketItem::isVariantSelected).findFirst().orElse(group.get(0));
    }

    public void selectVariant(String groupId, int position) {
        List<BasketItem> group = getVariantGroup(groupId);
        if (group.stream().noneMatch(i -> i.getPosition() == position)) {
            throw new IllegalArgumentException("No variant at position " + position + " in group " + groupId);
        }
        group.forEach(i -> i.setVariantSelected(i.getPosition() == position));
    }

    public void setBasketItems(List<BasketItem> basketItems) {
        this.basketItems = joinVariantGroups(basketItems.stream()
                .peek(i -> i.setSku(StringUtils.deleteWhitespace(i.getSku())))
                .toList());
        reindexPositions();
    }

    private static List<BasketItem> joinVariantGroups(List<BasketItem> items) {
        List<BasketItem> ordered = new LinkedList<>();
        for (BasketItem item : items) {
            ordered.add(insertionIndexWithinGroup(ordered, item), item);
        }
        normalizeVariantSelection(ordered);
        return ordered;
    }

    private static void normalizeVariantSelection(List<BasketItem> items) {
        Set<String> groupsWithSelection = new HashSet<>();
        for (BasketItem item : items) {
            if (!item.isInVariantGroup()) {
                item.setVariantSelected(false);
            } else if (item.isVariantSelected() && !groupsWithSelection.add(item.getVariantGroupId())) {
                item.setVariantSelected(false);
            }
        }
        for (BasketItem item : items) {
            if (item.isInVariantGroup() && groupsWithSelection.add(item.getVariantGroupId())) {
                item.setVariantSelected(true);
            }
        }
    }

    private static int insertionIndexWithinGroup(List<BasketItem> ordered, BasketItem item) {
        if (item.isInVariantGroup()) {
            for (int i = ordered.size() - 1; i >= 0; i--) {
                if (ordered.get(i).isInVariantGroup(item.getVariantGroupId())) {
                    return i + 1;
                }
            }
        }
        return ordered.size();
    }

    public void addBasketItem(BasketItem basketItem) {
        int lastSameCategoryIndex = lastIndexOfCategory(basketItem.getCategory());
        if (lastSameCategoryIndex >= 0) {
            basketItems.add(indexAfterVariantGroup(lastSameCategoryIndex), basketItem);
            reindexPositions();
            return;
        }

        int bandStart = basketItem.isService() ? PositionGroup.SERVICE_GROUP_START : 0;
        int next = basketItems.stream()
                .filter(i -> i.isService() == basketItem.isService())
                .mapToInt(BasketItem::getPosition)
                .filter(p -> p >= bandStart)
                .max().orElse(bandStart - 1) + 1;
        basketItem.setPosition(next);
        basketItems.add(basketItem);
    }

    public void addBasketItemInCategoryOrder(BasketItem basketItem, Map<String, Integer> categorySequenceNumbers) {
        Integer sequenceNumber = basketItem.isService() ? null : sequenceNumberOf(basketItem, categorySequenceNumbers);
        if (sequenceNumber == null || lastIndexOfCategory(basketItem.getCategory()) >= 0) {
            addBasketItem(basketItem);
            return;
        }

        int index = 0;
        while (index < basketItems.size() && staysBefore(basketItems.get(index), sequenceNumber, categorySequenceNumbers)) {
            index++;
        }
        basketItems.add(index, basketItem);
        reindexPositions();
    }

    private boolean staysBefore(BasketItem existing, int sequenceNumber, Map<String, Integer> categorySequenceNumbers) {
        if (existing.isService()) {
            return false;
        }
        Integer existingSequenceNumber = sequenceNumberOf(existing, categorySequenceNumbers);
        return existingSequenceNumber != null && existingSequenceNumber <= sequenceNumber;
    }

    private static Integer sequenceNumberOf(BasketItem basketItem, Map<String, Integer> categorySequenceNumbers) {
        return basketItem.getCategory() == null ? null : categorySequenceNumbers.get(basketItem.getCategory());
    }

    private int lastIndexOfCategory(String category) {
        for (int i = basketItems.size() - 1; i >= 0; i--) {
            if (category != null && category.equals(basketItems.get(i).getCategory())) {
                return i;
            }
        }
        return -1;
    }

    private int indexAfterVariantGroup(int index) {
        String groupId = basketItems.get(index).getVariantGroupId();
        int next = index + 1;
        while (groupId != null && next < basketItems.size() && basketItems.get(next).isInVariantGroup(groupId)) {
            next++;
        }
        return next;
    }

    public void removeBasketItem(int index) {
        basketItems.remove(index);
    }

    private void reindexPositions() {
        int productPosition = 0;
        int servicePosition = PositionGroup.SERVICE_GROUP_START;
        for (BasketItem item : basketItems) {
            item.setPosition(item.isService() ? servicePosition++ : productPosition++);
        }
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getExpiresAt() { return expiresAt; }

    public void setExpiresAt(LocalDateTime expiresAt) { this.expiresAt = expiresAt; }

    public BillingDetails getBillingDetails() {
        return billingDetails;
    }

    public void setBillingDetails(BillingDetails billingDetails) {
        this.billingDetails = billingDetails;
    }

    public ShippingDetails getShippingDetails() {
        return shippingDetails;
    }

    public void setShippingDetails(ShippingDetails shippingDetails) {
        this.shippingDetails = shippingDetails;
    }

    public String getAffiliateId() {
        return affiliateId;
    }

    public void setAffiliateId(String affiliateId) {
        this.affiliateId = affiliateId;
    }

    public String getComment() { return comment; }

    public void setComment(String comment) { this.comment = comment; }

    public String getDeliveryOptionId() { return deliveryOptionId; }

    public void setDeliveryOptionId(String deliveryOptionId) { this.deliveryOptionId = deliveryOptionId; }

    public String getDiscountCode() { return discountCode; }

    public void setDiscountCode(String discountCode) { this.discountCode = isBlank(discountCode) ? null : discountCode; }

    @DynamoDBIgnore
    public boolean hasDiscountCode() { return discountCode != null; }

    public double getDiscountAmount() { return discountAmount; }

    public void setDiscountAmount(double discountAmount) { this.discountAmount = discountAmount; }

    @DynamoDBIgnore
    public boolean hasPromotions() { return !hasDiscountCode() && discountAmount > 0; }

    public ContactDetails getContactDetails() { return contactDetails; }

    public void setContactDetails(ContactDetails contactDetails) { this.contactDetails = contactDetails; }

    public String getGclid() { return gclid; }

    public void setGclid(String gclid) { this.gclid = gclid; }

    public FulfilmentType getFulfilmentType() {
        return fulfilmentType;
    }

    public void setFulfilmentType(FulfilmentType fulfilmentType) {
        this.fulfilmentType = fulfilmentType;
    }

    public boolean isShowPrices() {
        return showPrices;
    }

    public void setShowPrices(boolean showPrices) {
        this.showPrices = showPrices;
    }

    public OrderSource getSource() {
        return source;
    }

    public void setSource(OrderSource source) {
        this.source = source;
    }

    @DynamoDBIgnore
    public Basket deepCopy(String suffix, BasketType desiredType) {
        Basket copy = new Basket(storeId);
        copy.setType(desiredType);
        copy.setName(name + suffix);
        copy.setBasketItems(new LinkedList<>(basketItems));
        copy.setFulfilmentType(fulfilmentType);
        copy.setShowPrices(showPrices);
        copy.setComment(comment);
        copy.setDeliveryOptionId(deliveryOptionId);
        copy.setContactDetails(null);
        copy.setGclid(null);
        return copy;
    }

    @DynamoDBIgnore
    public boolean isExpired() {
        return type == BasketType.Offer && expiresAt != null && LocalDateTime.now().isAfter(expiresAt);
    }

    @DynamoDBIgnore
    public long getHoursToExpiry() {
        if (expiresAt == null) {
            return 0;
        }
        return Math.max(0, Duration.between(LocalDateTime.now(), expiresAt).toHours());
    }

    @DynamoDBIgnore
    public long getDaysToExpiry() {
        return getHoursToExpiry() / 24;
    }

    @DynamoDBIgnore
    public double getTotalPrice() {
        return getEffectiveBasketItems().stream()
                .mapToDouble(BasketItem::getTotalPrice)
                .sum();
    }

    @DynamoDBIgnore
    public double getTotalCost() {
        return getEffectiveBasketItems().stream()
                .mapToDouble(BasketItem::getTotalCost)
                .sum();
    }

    @DynamoDBIgnore
    public String createOfferUrl(String domain) {
        return domain + "/store/" + this.storeId + offerPathSegment() + this.basketId;
    }

    private String offerPathSegment() {
        return createdSinceClientOfferUrlCutoff() ? "/client/offer/" : "/individual/offer/";
    }

    private boolean createdSinceClientOfferUrlCutoff() {
        return createdAt != null && !createdAt.isBefore(CLIENT_OFFER_URL_SINCE);
    }

    @DynamoDBIgnore
    public String getShortenedBasketId() {
        return ConversionUtil.getShortenedId(basketId);
    }

    @DynamoDBIgnore
    public Optional<DeliveryOption> resolveDeliveryOption(Store store) {
        if (deliveryOptionId == null) return Optional.empty();
        return Optional.of(store.getCheckoutConfiguration().findDeliveryOption(deliveryOptionId));
    }

    @DynamoDBIgnore
    public double getDeliveryPrice(Store store) {
        return resolveDeliveryOption(store).map(DeliveryOption::getPrice).orElse(0.0);
    }

    @DynamoDBIgnore
    public Optional<BasketItem> getShippingItem() {
        return basketItems.stream()
                .filter(i -> i.isService())
                .filter(BasketItem::isShippingItem)
                .findFirst();
    }

    @DynamoDBIgnore
    public static Builder builder(Store store) {
        return new Builder(store.getStoreId())
                .withFulfilmentType(store.getDefaultFulfilmentType());
    }

    public Long getVersion() {
        return version;
    }

    public void setVersion(Long version) {
        this.version = version;
    }

    public static class Builder {

        private final Basket basket;

        public Builder(String storeId) {
            this.basket = new Basket(storeId);
        }

        public Builder withBasketId(String basketId) {
            this.basket.setBasketId(basketId);
            return this;
        }

        public Builder withType(BasketType type) {
            this.basket.setType(type);
            return this;
        }

        public Builder withName(String name) {
            this.basket.setName(name);
            return this;
        }

        public Builder withAffiliateId(String affiliateId) {
            this.basket.setAffiliateId(affiliateId);
            return this;
        }

        public Builder withBasketItems(List<BasketItem> basketItems) {
            this.basket.setBasketItems(basketItems.stream().filter(BasketItem::isComplete).collect(Collectors.toList()));
            return this;
        }

        public Builder withFulfilmentType(FulfilmentType fulfilmentType) {
            this.basket.setFulfilmentType(fulfilmentType);
            return this;
        }

        public Builder withShowPrices(boolean showPrices) {
            this.basket.setShowPrices(showPrices);
            return this;
        }

        public Builder withBillingDetails(BillingDetails billingDetails) {
            this.basket.setBillingDetails(billingDetails);
            return this;
        }

        public Builder withShippingDetails(ShippingDetails shippingDetails) {
            this.basket.setShippingDetails(shippingDetails);
            return this;
        }

        public Builder withSource(OrderSource orderSource) {
            this.basket.setSource(orderSource);
            return this;
        }

        public Builder withDeliveryOptionId(String deliveryOptionId) {
            this.basket.setDeliveryOptionId(deliveryOptionId);
            return this;
        }

        public Builder withPaymentSource(PaymentSource paymentSource) {
            this.basket.setPaymentSource(paymentSource);
            return this;
        }

        public Builder withContactDetails(ContactDetails contactDetails) {
            this.basket.setContactDetails(contactDetails);
            return this;
        }

        public Builder withGclid(String gclid) {
            this.basket.setGclid(gclid);
            return this;
        }

        public Basket build() {
            return basket;
        }
    }
}
