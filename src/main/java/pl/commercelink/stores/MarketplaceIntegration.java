package pl.commercelink.stores;

import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBAttribute;
import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBDocument;
import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBTypeConverted;
import lombok.Getter;
import lombok.Setter;
import org.springframework.format.annotation.DateTimeFormat;
import pl.commercelink.starter.dynamodb.DynamoDbLocalDateTimeConverter;

import java.time.LocalDateTime;

@DynamoDBDocument
public class MarketplaceIntegration {

    @DynamoDBAttribute(attributeName = "name")
    private String name;
    @DynamoDBAttribute(attributeName = "lastFetchedAt")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @DynamoDBTypeConverted(converter = DynamoDbLocalDateTimeConverter.class)
    private LocalDateTime lastFetchedAt;
    @DynamoDBAttribute(attributeName = "loggedIn")
    private boolean loggedIn;
    @DynamoDBAttribute(attributeName = "ordersImportSchedule")
    private String ordersImportSchedule;
    @DynamoDBAttribute(attributeName = "returnsImportSchedule")
    private String returnsImportSchedule;
    /**
     * Whether the nightly sweep orders offer matching for this connection. Null until it is first set (connections saved
     * before the field existed included), read as off; the operator's first manual run switches it on only while null,
     * so a connection switched off stays off.
     */
    @DynamoDBAttribute(attributeName = "offerMatchingScheduled")
    private Boolean offerMatchingScheduled;
    /**
     * Whether an imported order comes in with a payment for its whole value. For a marketplace that keeps the customer's
     * money and pays it out less its fees and shipping costs, so that no transfer ever matches an order.
     */
    @DynamoDBAttribute(attributeName = "ordersPaidOnImport")
    @Getter
    @Setter
    private boolean ordersPaidOnImport;

    public MarketplaceIntegration() {
    }

    public MarketplaceIntegration(String name) {
        this.name = name;
        this.loggedIn = true;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public LocalDateTime getLastFetchedAt() {
        return lastFetchedAt;
    }

    public void setLastFetchedAt(LocalDateTime lastFetchedAt) {
        this.lastFetchedAt = lastFetchedAt;
    }

    public boolean isLoggedIn() {
        return loggedIn;
    }

    public void setLoggedIn(boolean loggedIn) {
        this.loggedIn = loggedIn;
    }

    public String getOrdersImportSchedule() {
        return ordersImportSchedule;
    }

    public void setOrdersImportSchedule(String ordersImportSchedule) {
        this.ordersImportSchedule = ordersImportSchedule;
    }

    public String getReturnsImportSchedule() {
        return returnsImportSchedule;
    }

    public void setReturnsImportSchedule(String returnsImportSchedule) {
        this.returnsImportSchedule = returnsImportSchedule;
    }

    public Boolean getOfferMatchingScheduled() {
        return offerMatchingScheduled;
    }

    public void setOfferMatchingScheduled(Boolean offerMatchingScheduled) {
        this.offerMatchingScheduled = offerMatchingScheduled;
    }

    // No get/is prefix: the DynamoDB mapper would take it for a second attribute.
    public boolean runsOfferMatchingDaily() {
        return Boolean.TRUE.equals(offerMatchingScheduled);
    }
}
