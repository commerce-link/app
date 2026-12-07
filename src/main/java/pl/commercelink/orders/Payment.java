package pl.commercelink.orders;

import com.amazonaws.services.dynamodbv2.datamodeling.*;
import org.apache.commons.lang3.StringUtils;
import org.springframework.format.annotation.DateTimeFormat;
import pl.commercelink.payments.api.PaymentSource;
import pl.commercelink.starter.dynamodb.DynamoDbLocalDateConverter;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

import static org.apache.commons.lang3.StringUtils.isNotBlank;

@DynamoDBDocument
public class Payment {
    @DynamoDBAttribute(attributeName = "referenceNo")
    private String referenceNo;
    @DynamoDBAttribute(attributeName = "name")
    private String name;
    @DynamoDBAttribute(attributeName = "source")
    @DynamoDBTypeConvertedEnum
    private PaymentSource source;
    @DynamoDBAttribute(attributeName = "direction")
    @DynamoDBTypeConvertedEnum
    private PaymentDirection direction = PaymentDirection.Incoming;
    @DynamoDBAttribute(attributeName = "amount")
    private double amount;
    @DynamoDBAttribute(attributeName = "fee")
    private double fee;
    @DynamoDBAttribute(attributeName = "expectedAmount")
    private Double expectedAmount;
    @DynamoDBAttribute(attributeName = "bankTransactionNo")
    private String bankTransactionNo;
    @DynamoDBAttribute(attributeName = "bankTransactionDate")
    @DynamoDBTypeConverted(converter = DynamoDbLocalDateConverter.class)
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate bankTransactionDate;


    public Payment() {
    }

    public Payment(PaymentSource source) {
        this.source = source;
    }

    public Payment(String referenceNo, String name, PaymentSource source, double amount, double fee) {
        this(referenceNo, name, source, PaymentDirection.Incoming, amount, fee, null, null);
    }

    public Payment(String referenceNo, String name, PaymentSource source, PaymentDirection direction, double amount, double fee, String bankTransactionNo, LocalDate bankTransactionDate) {
        this.referenceNo = referenceNo;
        this.name = name;
        this.source = source;
        this.direction = direction;
        this.amount = amount;
        this.fee = fee;
        this.bankTransactionNo = bankTransactionNo;
        this.bankTransactionDate = bankTransactionDate;
    }

    public static Payment bankTransfer(String referenceNo, String name, double amount) {
        return new Payment(referenceNo, name, PaymentSource.BankTransfer, amount, 0);
    }

    public static Payment outgoingBankTransfer(String referenceNo, String name, double amount) {
        return new Payment(referenceNo, name, PaymentSource.BankTransfer, PaymentDirection.Outgoing, amount, 0, null, null);
    }

    // required by dynamodb
    public String getReferenceNo() {
        return referenceNo;
    }

    public void setReferenceNo(String referenceNo) {
        this.referenceNo = referenceNo;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public PaymentSource getSource() {
        return source;
    }

    public void setSource(PaymentSource source) {
        this.source = source;
    }

    public PaymentDirection getDirection() {
        return direction;
    }

    public void setDirection(PaymentDirection direction) {
        this.direction = direction;
    }

    public double getAmount() {
        return amount;
    }

    public void setAmount(double amount) {
        this.amount = amount;
    }

    public double getFee() {
        return fee;
    }

    public void setFee(double fee) {
        this.fee = fee;
    }

    @DynamoDBIgnore
    public double getAppliedAmount() {
        return direction == PaymentDirection.Outgoing ? amount - fee : amount;
    }

    public String getBankTransactionNo() {
        return bankTransactionNo;
    }

    public void setBankTransactionNo(String bankTransactionNo) {
        this.bankTransactionNo = bankTransactionNo;
    }

    public LocalDate getBankTransactionDate() {
        return bankTransactionDate;
    }

    public void setBankTransactionDate(LocalDate bankTransactionDate) {
        this.bankTransactionDate = bankTransactionDate;
    }

    /** What a pending payment waits for; null for the one waiting for the rest of the order. */
    public Double getExpectedAmount() {
        return expectedAmount;
    }

    public void setExpectedAmount(Double expectedAmount) {
        this.expectedAmount = expectedAmount;
    }

    @DynamoDBIgnore
    public boolean isUnsettled() {
        return amount == 0;
    }

    @DynamoDBIgnore
    public boolean waitsForRest() {
        return isUnsettled() && expectedAmount == null;
    }

    @DynamoDBIgnore
    public boolean isComplete() {
        return source != null && (isNotBlank(referenceNo) || amount != 0 || fee > 0);
    }

    @DynamoDBIgnore
    public Payment split(double movedAmount) {
        double splitFee = amount > 0 ? round(fee * movedAmount / amount) : 0;

        this.amount = round(amount - movedAmount);
        this.fee = round(fee - splitFee);

        return new Payment(referenceNo, name, source, direction, movedAmount, splitFee, bankTransactionNo, bankTransactionDate);
    }

    @DynamoDBIgnore
    public void absorb(Payment other) {
        this.amount = round(amount + other.amount);
        this.fee = round(fee + other.fee);
    }

    @DynamoDBIgnore
    public boolean matches(Payment other) {
        if (isNotBlank(bankTransactionNo) && isNotBlank(other.bankTransactionNo)) {
            return StringUtils.equals(bankTransactionNo, other.bankTransactionNo);
        }

        if (isNotBlank(referenceNo) && isNotBlank(other.referenceNo)) {
            return StringUtils.equals(referenceNo, other.referenceNo);
        }

        return false;
    }

    private static double round(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
