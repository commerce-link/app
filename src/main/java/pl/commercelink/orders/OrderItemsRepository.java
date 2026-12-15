package pl.commercelink.orders;

import com.amazonaws.services.dynamodbv2.AmazonDynamoDB;
import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBQueryExpression;
import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBScanExpression;
import com.amazonaws.services.dynamodbv2.model.AttributeValue;
import org.springframework.stereotype.Component;
import pl.commercelink.starter.dynamodb.DynamoDbRepository;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Component
public class OrderItemsRepository extends DynamoDbRepository<OrderItem> {

    // position first (products, services, delivery bands), then the dearer item of a position first
    private static final Comparator<OrderItem> ITEM_ORDER = Comparator.comparingInt(OrderItem::getPosition)
            .thenComparing(Comparator.comparingDouble(OrderItem::getPrice).reversed());

    public OrderItemsRepository(AmazonDynamoDB amazonDynamoDB) {
        super(amazonDynamoDB);
    }

    public OrderItem findById(String orderId, String orderItemId) {
        return dynamoDBMapper.load(OrderItem.class, orderId, orderItemId);
    }

    public List<OrderItem> findByOrderId(String orderId) {
        Map<String, AttributeValue> eav = new HashMap<>();
        eav.put(":orderId", new AttributeValue().withS(orderId));

        DynamoDBScanExpression scanExpression = new DynamoDBScanExpression()
                .withFilterExpression("orderId = :orderId")
                .withExpressionAttributeValues(eav);

        return scanAndSort(scanExpression);
    }

    /**
     * The order's items as every write acknowledged before this call left them: one consistent query on the order's
     * partition, for a reader that follows a writer in another process (a queue message sent after the save).
     */
    public List<OrderItem> findByOrderIdConsistently(String orderId) {
        Map<String, AttributeValue> eav = new HashMap<>();
        eav.put(":orderId", new AttributeValue().withS(orderId));
        DynamoDBQueryExpression<OrderItem> query = new DynamoDBQueryExpression<OrderItem>()
                .withKeyConditionExpression("orderId = :orderId")
                .withExpressionAttributeValues(eav)
                .withConsistentRead(true);
        return dynamoDBMapper.query(OrderItem.class, query).stream()
                .sorted(ITEM_ORDER)
                .collect(Collectors.toList());
    }

    /**
     * The items of each given order (keys in the given order), each list sorted like scanAndSort. orderId is the
     * table's hash key, so every order is one query on its own partition; findByOrderId filters a scan of the whole
     * table, which a page of printed order cards would repeat up to 50 times.
     */
    public Map<String, List<OrderItem>> findByOrderIds(List<String> orderIds) {
        Map<String, List<OrderItem>> items = new LinkedHashMap<>();
        for (String orderId : orderIds) {
            if (items.containsKey(orderId)) {
                continue;
            }
            Map<String, AttributeValue> eav = new HashMap<>();
            eav.put(":orderId", new AttributeValue().withS(orderId));
            DynamoDBQueryExpression<OrderItem> query = new DynamoDBQueryExpression<OrderItem>()
                    .withKeyConditionExpression("orderId = :orderId")
                    .withExpressionAttributeValues(eav);
            items.put(orderId, dynamoDBMapper.query(OrderItem.class, query).stream()
                    .sorted(ITEM_ORDER)
                    .collect(Collectors.toList()));
        }
        return items;
    }

    public List<OrderItem> findByDeliveryId(String deliveryId) {
        Map<String, AttributeValue> eav = new HashMap<>();
        eav.put(":deliveryId", new AttributeValue().withS(deliveryId));

        DynamoDBScanExpression scanExpression = new DynamoDBScanExpression()
                .withFilterExpression("deliveryId = :deliveryId")
                .withExpressionAttributeValues(eav);

        return scanAndSort(scanExpression);
    }

    public List<OrderItem> findByClaimedDeliveryId(String deliveryId) {
        Map<String, AttributeValue> eav = new HashMap<>();
        eav.put(":deliveryId", new AttributeValue().withS(deliveryId));

        DynamoDBQueryExpression<OrderItem> queryExpression = new DynamoDBQueryExpression<OrderItem>()
                .withIndexName("ClaimedDeliveryIdIndex")
                .withConsistentRead(false)
                .withKeyConditionExpression("claimedDeliveryId = :deliveryId")
                .withExpressionAttributeValues(eav);

        return dynamoDBMapper.query(OrderItem.class, queryExpression);
    }

    public List<OrderItem> findByOrderIdAndStatus(String orderId, FulfilmentStatus status) {
        Map<String, AttributeValue> eav = new HashMap<>();
        eav.put(":orderId", new AttributeValue().withS(orderId));
        eav.put(":status", new AttributeValue().withS(status.name()));

        Map<String, String> ean = new HashMap<>();
        ean.put("#status", "status");

        DynamoDBScanExpression scanExpression = new DynamoDBScanExpression()
                .withFilterExpression("orderId = :orderId and #status = :status")
                .withExpressionAttributeValues(eav)
                .withExpressionAttributeNames(ean);

        return scanAndSort(scanExpression);
    }

    public List<OrderItem> findByOrderIdAndStatuses(String orderId, List<FulfilmentStatus> statuses) {
        Map<String, AttributeValue> eav = new HashMap<>();
        eav.put(":orderId", new AttributeValue().withS(orderId));

        Map<String, String> ean = new HashMap<>();
        ean.put("#status", "status");

        DynamoDBScanExpression scanExpression = new DynamoDBScanExpression()
                .withFilterExpression("orderId = :orderId and #status IN (" + buildStatusesFilter(statuses, eav) + ")")
                .withExpressionAttributeValues(eav)
                .withExpressionAttributeNames(ean);

        return scanAndSort(scanExpression);
    }

    public List<String> findByDeliveryIdAndStatuses(String deliveryId, List<FulfilmentStatus> statuses) {
        Map<String, AttributeValue> eav = new HashMap<>();
        eav.put(":deliveryId", new AttributeValue().withS(deliveryId));

        Map<String, String> ean = new HashMap<>();
        ean.put("#status", "status");

        DynamoDBScanExpression scanExpression = new DynamoDBScanExpression()
                .withFilterExpression("deliveryId = :deliveryId and #status IN (" + buildStatusesFilter(statuses, eav) + ")")
                .withExpressionAttributeValues(eav)
                .withExpressionAttributeNames(ean);

        return dynamoDBMapper.scan(OrderItem.class, scanExpression)
                .stream()
                .map(OrderItem::getOrderId)
                .distinct()
                .collect(Collectors.toList());
    }

    public List<OrderItem> findBySerialNo(String serialNo) {
        Map<String, AttributeValue> eav = new HashMap<>();
        eav.put(":serialNo", new AttributeValue().withS(serialNo));

        DynamoDBScanExpression scanExpression = new DynamoDBScanExpression()
                .withFilterExpression("contains(serialNo, :serialNo)")
                .withExpressionAttributeValues(eav);

        return dynamoDBMapper.scan(OrderItem.class, scanExpression);
    }

    private String buildStatusesFilter(List<FulfilmentStatus> statuses, Map<String, AttributeValue> eav) {
        StringBuilder statusFilter = new StringBuilder();
        for (int i = 0; i < statuses.size(); i++) {
            String key = ":status" + i;
            eav.put(key, new AttributeValue().withS(statuses.get(i).name()));
            statusFilter.append(key);
            if (i < statuses.size() - 1) {
                statusFilter.append(", ");
            }
        }
        return statusFilter.toString();
    }

    public List<OrderItem> scanAndSort(DynamoDBScanExpression scanExpression) {
        return dynamoDBMapper.scan(OrderItem.class, scanExpression)
                .stream()
                .sorted(ITEM_ORDER)
                .collect(Collectors.toList());
    }

}
