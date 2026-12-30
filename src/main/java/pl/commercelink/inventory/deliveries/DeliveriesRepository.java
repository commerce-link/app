package pl.commercelink.inventory.deliveries;

import com.amazonaws.services.dynamodbv2.AmazonDynamoDB;
import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBMapperConfig;
import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBQueryExpression;
import com.amazonaws.services.dynamodbv2.model.AttributeValue;
import com.amazonaws.services.dynamodbv2.model.QueryRequest;
import com.amazonaws.services.dynamodbv2.model.QueryResult;
import com.amazonaws.services.dynamodbv2.model.Select;
import org.springframework.stereotype.Component;
import pl.commercelink.starter.dynamodb.DynamoDbRepository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.isNotBlank;
import static org.apache.commons.lang3.StringUtils.trimToNull;

@Component
public class  DeliveriesRepository extends DynamoDbRepository<Delivery> {

    public DeliveriesRepository(AmazonDynamoDB amazonDynamoDB) {
        super(amazonDynamoDB);
    }

    public Delivery findById(String storeId, String deliveryId) {
        return dynamoDBMapper.load(Delivery.class, storeId, deliveryId);
    }

    /** The store's deliveries with these ids, read in batches of 100 keys; ids not in the store are absent. */
    public List<Delivery> findAllByIds(String storeId, Collection<String> deliveryIds) {
        List<Delivery> keys = deliveryIds.stream().distinct().map(id -> {
            Delivery key = new Delivery();
            key.setStoreId(storeId);
            key.setDeliveryId(id);
            return key;
        }).toList();
        if (keys.isEmpty()) {
            return List.of();
        }
        return dynamoDBMapper.batchLoad(keys).values().stream().flatMap(List::stream).map(Delivery.class::cast).toList();
    }

    /**
     * For callers that read a delivery back in the same request that wrote it - an eventually consistent
     * read can still answer with the replica from before the write, and a delivery that reads as missing
     * silently changes a decision (see DropshipItemLookup).
     */
    public Delivery findByIdConsistently(String storeId, String deliveryId) {
        return dynamoDBMapper.load(Delivery.class, storeId, deliveryId, DynamoDBMapperConfig.builder()
                .withConsistentReads(DynamoDBMapperConfig.ConsistentReads.CONSISTENT)
                .build());
    }

    /**
     * The supplier's newest delivery with this order number, compared like the invoicing side does (Invoice.hasOrderId):
     * trimmed and ignoring case, which a filter expression cannot do. The delivery is partial and must never be saved back.
     */
    public Optional<Delivery> findNewestByOrderNumber(String storeId, String provider, String orderNumber) {
        Delivery deliveryKey = new Delivery();
        deliveryKey.setStoreId(storeId);

        DynamoDBQueryExpression<Delivery> queryExpression = new DynamoDBQueryExpression<Delivery>()
                .withHashKeyValues(deliveryKey)
                .withFilterExpression("provider = :provider")
                .withExpressionAttributeValues(Map.of(":provider", new AttributeValue().withS(provider)))
                .withProjectionExpression("storeId, deliveryId, externalDeliveryId, orderedAt")
                .withConsistentRead(true);

        String wanted = orderNumber.trim();
        return dynamoDBMapper.query(Delivery.class, queryExpression)
                .stream()
                .filter(delivery -> wanted.equalsIgnoreCase(trimToNull(delivery.getExternalDeliveryId())))
                .max(Comparator.comparing(Delivery::getOrderedAt, Comparator.nullsFirst(Comparator.naturalOrder())));
    }

    /**
     * The delivery that already holds this invoice, as a document of any type. Documents are a list of maps, which a
     * filter expression cannot search by a field, so they are matched here. The delivery is partial - the keys and the
     * documents only - and must never be saved back.
     */
    public Optional<Delivery> findByInvoiceId(String storeId, String invoiceId) {
        Delivery deliveryKey = new Delivery();
        deliveryKey.setStoreId(storeId);

        DynamoDBQueryExpression<Delivery> queryExpression = new DynamoDBQueryExpression<Delivery>()
                .withHashKeyValues(deliveryKey)
                .withProjectionExpression("storeId, deliveryId, documents")
                .withConsistentRead(true);

        return dynamoDBMapper.query(Delivery.class, queryExpression)
                .stream()
                .filter(delivery -> delivery.getDocuments().stream().anyMatch(document -> document.hasId(invoiceId)))
                .findFirst();
    }

    public Optional<Delivery> findByPurchaseRef(String storeId, String purchaseRef) {
        Delivery deliveryKey = new Delivery();
        deliveryKey.setStoreId(storeId);

        Map<String, AttributeValue> expressionAttributeValues = new HashMap<>();
        expressionAttributeValues.put(":purchaseRef", new AttributeValue().withS(purchaseRef));

        DynamoDBQueryExpression<Delivery> queryExpression = new DynamoDBQueryExpression<Delivery>()
                .withHashKeyValues(deliveryKey)
                .withFilterExpression("purchaseRef = :purchaseRef")
                .withExpressionAttributeValues(expressionAttributeValues)
                .withConsistentRead(true);

        return dynamoDBMapper.query(Delivery.class, queryExpression)
                .stream()
                .findFirst();
    }

    public List<Delivery> findAll(String storeId, LocalDateTime from, LocalDateTime to) {
        Delivery deliveryKey = new Delivery();
        deliveryKey.setStoreId(storeId);

        Map<String, AttributeValue> expressionAttributeValues = new HashMap<>();
        expressionAttributeValues.put(":from", new AttributeValue().withS(from.toString()));
        expressionAttributeValues.put(":to", new AttributeValue().withS(to.toString()));

        DynamoDBQueryExpression<Delivery> queryExpression = new DynamoDBQueryExpression<Delivery>()
                .withHashKeyValues(deliveryKey)
                .withFilterExpression("orderedAt BETWEEN :from AND :to")
                .withExpressionAttributeValues(expressionAttributeValues);

        return dynamoDBMapper.query(Delivery.class, queryExpression);
    }

    public List<Delivery> findUnpaidDeliveries(String storeId) {
        Delivery deliveryKey = new Delivery();
        deliveryKey.setStoreId(storeId);

        Map<String, AttributeValue> expressionAttributeValues = new HashMap<>();
        expressionAttributeValues.put(":true", new AttributeValue().withN("1"));

        DynamoDBQueryExpression<Delivery> queryExpression = new DynamoDBQueryExpression<Delivery>()
                .withHashKeyValues(deliveryKey)
                .withFilterExpression("attribute_not_exists(paid) OR paid <> :true")
                .withExpressionAttributeValues(expressionAttributeValues);

        return dynamoDBMapper.query(Delivery.class, queryExpression)
                .stream()
                .sorted(Comparator.comparing(Delivery::getPaymentDueDate, Comparator.nullsLast(Comparator.naturalOrder())))
                .collect(Collectors.toList());
    }

    public static final String LIST_INDEX = "StoreIdDeliveryListSortKeyIndex";

    /**
     * The store's deliveries on their way (spec §7.2). Like every list read below it answers with partial deliveries -
     * only the attributes StoreIdDeliveryListSortKeyIndex carries - which must never be saved back.
     */
    public List<Delivery> findInTransit(String storeId) {
        return readList(storeId, "begins_with(deliveryListSortKey, :lo)", DeliveryListKey.IN_TRANSIT, null,
                key -> key.startsWith(DeliveryListKey.IN_TRANSIT));
    }

    /** Received deliveries still waiting for a purchase invoice, over the whole history. Partial, see findInTransit. */
    public List<Delivery> findToSettle(String storeId) {
        return readList(storeId, "begins_with(deliveryListSortKey, :lo)", DeliveryListKey.TO_SETTLE, null,
                key -> key.startsWith(DeliveryListKey.TO_SETTLE));
    }

    /**
     * How many received deliveries wait for a purchase invoice: a COUNT on the index, so the tile does not read the
     * backlog on every view. The index entry is not re-checked against the delivery's recomputed key, so a stale entry
     * (a writer that does not maintain deliveryListSortKey) can be counted that findToSettle would drop; acceptable for a tile.
     */
    public long countToSettle(String storeId) {
        Map<String, AttributeValue> eav = Map.of(":storeId", new AttributeValue(storeId),
                ":lo", new AttributeValue(DeliveryListKey.TO_SETTLE));
        long count = 0;
        Map<String, AttributeValue> startKey = null;
        do {
            QueryResult page = amazonDynamoDB.query(new QueryRequest()
                    .withTableName("Deliveries")
                    .withIndexName(LIST_INDEX)
                    .withSelect(Select.COUNT)
                    .withKeyConditionExpression("storeId = :storeId AND begins_with(deliveryListSortKey, :lo)")
                    .withExpressionAttributeValues(eav)
                    .withExclusiveStartKey(startKey));
            count += page.getCount();
            startKey = page.getLastEvaluatedKey();
        } while (startKey != null && !startKey.isEmpty());
        return count;
    }

    /**
     * Received deliveries whose reception is on or after the given day; null means the whole history. The list filters
     * by the day a delivery was created (orderedAt), which the index does not carry, but a delivery is never received
     * before it is created, so every delivery created since that day is among these; the caller narrows the rest by
     * orderedAt. Partial, see findInTransit.
     */
    public List<Delivery> findReceivedSince(String storeId, LocalDate since) {
        List<Delivery> result = new ArrayList<>();
        for (String prefix : List.of(DeliveryListKey.TO_SETTLE, DeliveryListKey.SETTLED)) {
            String lo = since == null ? prefix : DeliveryListKey.receivedBound(prefix, since, false);
            String hi = prefix + "\uffff";
            result.addAll(readList(storeId, "deliveryListSortKey BETWEEN :lo AND :hi", lo, hi,
                    key -> key.compareTo(lo) >= 0 && key.compareTo(hi) <= 0));
        }
        return result;
    }

    /** A delivery number typed from the list (its first 8 characters) or whole; the table key, no index needed. */
    public List<Delivery> findByDeliveryIdPrefix(String storeId, String prefix) {
        if (isBlank(prefix)) {
            return List.of();
        }
        Map<String, AttributeValue> eav = Map.of(":storeId", new AttributeValue(storeId), ":p", new AttributeValue(prefix));
        return new ArrayList<>(dynamoDBMapper.query(Delivery.class, new DynamoDBQueryExpression<Delivery>()
                .withKeyConditionExpression("storeId = :storeId AND begins_with(deliveryId, :p)")
                .withExpressionAttributeValues(eav)));
    }

    /**
     * One key range of StoreIdDeliveryListSortKeyIndex, every page followed. Each delivery's key is recomputed from the
     * projected attributes and an entry whose stored key no longer matches is dropped (the same guard as
     * OrdersRepository.findByStoreAndStatuses): it protects against a writer that does not maintain deliveryListSortKey,
     * such as the previous app version during a rollback, which leaves the stored key behind the delivery's real state.
     * There is no fallback: while the index is missing or still being built (V020 creates it at start-up) the
     * DynamoDB error propagates.
     */
    private List<Delivery> readList(String storeId, String keyCondition, String lo, String hi, Predicate<String> keyMatches) {
        Map<String, AttributeValue> eav = new HashMap<>();
        eav.put(":storeId", new AttributeValue(storeId));
        eav.put(":lo", new AttributeValue(lo));
        if (hi != null) {
            eav.put(":hi", new AttributeValue(hi));
        }
        List<Delivery> result = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            QueryResult page = amazonDynamoDB.query(new QueryRequest()
                    .withTableName("Deliveries")
                    .withIndexName(LIST_INDEX)
                    .withKeyConditionExpression("storeId = :storeId AND " + keyCondition)
                    .withExpressionAttributeValues(eav)
                    .withExclusiveStartKey(startKey));
            page.getItems().forEach(item -> result.add(dynamoDBMapper.marshallIntoObject(Delivery.class, item)));
            startKey = page.getLastEvaluatedKey();
        } while (startKey != null && !startKey.isEmpty());
        return result.stream().filter(d -> keyMatches.test(DeliveryListKey.of(d))).toList();
    }

    public List<Delivery> findPendingDeliveriesByProvider(String storeId, String provider, String excludedDeliveryId) {
        Delivery deliveryKey = new Delivery();
        deliveryKey.setStoreId(storeId);

        Map<String, AttributeValue> expressionAttributeValues = new HashMap<>();
        expressionAttributeValues.put(":null", new AttributeValue().withNULL(true));
        expressionAttributeValues.put(":provider", new AttributeValue().withS(provider));
        expressionAttributeValues.put(":dropship", new AttributeValue().withS(DeliveryType.DROPSHIP.name()));

        Map<String, String> expressionAttributeNames = Map.of("#type", "type");

        DynamoDBQueryExpression<Delivery> queryExpression = new DynamoDBQueryExpression<Delivery>()
                .withHashKeyValues(deliveryKey)
                .withFilterExpression("provider = :provider AND (attribute_not_exists(receivedAt) OR receivedAt = :null)"
                        + " AND (attribute_not_exists(#type) OR #type <> :dropship)")
                .withExpressionAttributeNames(expressionAttributeNames)
                .withExpressionAttributeValues(expressionAttributeValues);

        return dynamoDBMapper.query(Delivery.class, queryExpression)
                .stream()
                .filter(d -> !d.getDeliveryId().equals(excludedDeliveryId))
                .sorted(Comparator.comparing(Delivery::getOrderedAt))
                .collect(Collectors.toList());
    }

    public List<Delivery> findTrackableDropshipDeliveries(String storeId) {
        Delivery deliveryKey = new Delivery();
        deliveryKey.setStoreId(storeId);

        Map<String, AttributeValue> expressionAttributeValues = new HashMap<>();
        expressionAttributeValues.put(":null", new AttributeValue().withNULL(true));
        expressionAttributeValues.put(":dropship", new AttributeValue().withS(DeliveryType.DROPSHIP.name()));
        expressionAttributeValues.put(":pending", new AttributeValue().withS(DeliveryTrackingState.PENDING.name()));

        DynamoDBQueryExpression<Delivery> queryExpression = new DynamoDBQueryExpression<Delivery>()
                .withHashKeyValues(deliveryKey)
                .withFilterExpression("#type = :dropship"
                        + " AND (attribute_not_exists(receivedAt) OR receivedAt = :null)"
                        + " AND (attribute_not_exists(orderStatus) OR orderStatus = :null)"
                        + " AND attribute_exists(externalDeliveryId)"
                        + " AND (attribute_not_exists(tracking) OR attribute_not_exists(tracking.#st) OR tracking.#st = :pending)")
                .withExpressionAttributeNames(Map.of("#type", "type", "#st", "state"))
                .withExpressionAttributeValues(expressionAttributeValues);

        return dynamoDBMapper.query(Delivery.class, queryExpression)
                .stream()
                .filter(delivery -> isNotBlank(delivery.getExternalDeliveryId()))
                .sorted(Comparator.comparing(Delivery::getOrderedAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .collect(Collectors.toList());
    }
}
