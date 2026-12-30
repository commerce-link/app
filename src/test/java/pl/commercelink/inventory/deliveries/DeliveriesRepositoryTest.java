package pl.commercelink.inventory.deliveries;

import com.amazonaws.services.dynamodbv2.AmazonDynamoDB;
import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBMapper;
import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBQueryExpression;
import com.amazonaws.services.dynamodbv2.datamodeling.PaginatedQueryList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import pl.commercelink.documents.Document;
import pl.commercelink.documents.DocumentType;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DeliveriesRepositoryTest {

    @Mock
    private AmazonDynamoDB amazonDynamoDB;
    @Mock
    private DynamoDBMapper dynamoDBMapper;
    @Mock
    private PaginatedQueryList<Delivery> paginatedQueryList;

    private DeliveriesRepository deliveriesRepository;

    @BeforeEach
    void setup() {
        deliveriesRepository = new DeliveriesRepository(amazonDynamoDB);
        ReflectionTestUtils.setField(deliveriesRepository, "dynamoDBMapper", dynamoDBMapper);
    }

    @Test
    void trackableDropshipQueryFiltersOnTypeReceivedOrderStatusExternalIdAndNestedTrackingState() {
        // given
        Delivery withNumber = new Delivery("store-1", "ACME-DS-1", "Acme");
        withNumber.setType(DeliveryType.DROPSHIP);
        Delivery blankNumber = new Delivery("store-1", " ", "Acme");
        blankNumber.setType(DeliveryType.DROPSHIP);
        when(dynamoDBMapper.query(eq(Delivery.class), any(DynamoDBQueryExpression.class))).thenReturn(paginatedQueryList);
        when(paginatedQueryList.stream()).thenReturn(Stream.of(blankNumber, withNumber));

        // when
        List<Delivery> result = deliveriesRepository.findTrackableDropshipDeliveries("store-1");

        // then
        assertThat(result).containsExactly(withNumber);
        ArgumentCaptor<DynamoDBQueryExpression<Delivery>> captured = ArgumentCaptor.forClass(DynamoDBQueryExpression.class);
        verify(dynamoDBMapper).query(eq(Delivery.class), captured.capture());
        DynamoDBQueryExpression<Delivery> expression = captured.getValue();
        assertThat(expression.getFilterExpression())
                .contains("#type = :dropship")
                .contains("attribute_not_exists(receivedAt) OR receivedAt = :null")
                .contains("attribute_not_exists(orderStatus) OR orderStatus = :null")
                .contains("attribute_exists(externalDeliveryId)")
                .contains("attribute_not_exists(tracking) OR attribute_not_exists(tracking.#st) OR tracking.#st = :pending");
        assertThat(expression.getExpressionAttributeNames()).containsEntry("#type", "type");
        assertThat(expression.getExpressionAttributeNames()).containsEntry("#st", "state");
        assertThat(expression.getExpressionAttributeValues().get(":pending").getS()).isEqualTo("PENDING");
        assertThat(expression.getExpressionAttributeValues().get(":dropship").getS()).isEqualTo("DROPSHIP");
    }

    @Test
    void deliveryHoldingTheInvoiceIsFoundWhateverTheDocumentType() {
        // given
        Delivery other = new Delivery("store-1", "ZK/1", "Acme");
        Delivery invoiced = new Delivery("store-1", "ZK/2", "Acme");
        invoiced.addDocument(new Document("inv-9", "FV 9", "https://invoices.example/9", DocumentType.InvoiceVat));
        when(dynamoDBMapper.query(eq(Delivery.class), any(DynamoDBQueryExpression.class))).thenReturn(paginatedQueryList);
        when(paginatedQueryList.stream()).thenReturn(Stream.of(other, invoiced));

        // when
        Optional<Delivery> found = deliveriesRepository.findByInvoiceId("store-1", "inv-9");

        // then
        assertThat(found).containsSame(invoiced);
        ArgumentCaptor<DynamoDBQueryExpression<Delivery>> captured = ArgumentCaptor.forClass(DynamoDBQueryExpression.class);
        verify(dynamoDBMapper).query(eq(Delivery.class), captured.capture());
        assertThat(captured.getValue().getProjectionExpression()).isEqualTo("storeId, deliveryId, documents");
        assertThat(captured.getValue().isConsistentRead()).isTrue();
    }

    @Test
    void invoiceUnlinkedFromItsDeliveryIsFree() {
        // given
        Delivery delivery = new Delivery("store-1", "ZK/1", "Acme");
        Document proforma = new Document("inv-9", "PRO/9/2026", null, DocumentType.Proforma);
        delivery.addDocument(proforma);
        delivery.removeDocument(proforma);
        when(dynamoDBMapper.query(eq(Delivery.class), any(DynamoDBQueryExpression.class))).thenReturn(paginatedQueryList);
        when(paginatedQueryList.stream()).thenReturn(Stream.of(delivery));

        // when / then
        assertThat(deliveriesRepository.findByInvoiceId("store-1", "inv-9")).isEmpty();
    }

    @Test
    void deliveryOfTheSameOrderNumberIsFoundWhateverItsCaseAndSpaces() {
        // given
        Delivery other = delivery("ZS/1", LocalDateTime.of(2026, 12, 28, 9, 0));
        Delivery older = delivery("ZS/104518/2026", LocalDateTime.of(2026, 12, 1, 9, 0));
        Delivery newer = delivery("ZS/104518/2026", LocalDateTime.of(2026, 12, 20, 9, 0));
        Delivery withoutNumber = delivery(null, LocalDateTime.of(2026, 12, 29, 9, 0));
        when(dynamoDBMapper.query(eq(Delivery.class), any(DynamoDBQueryExpression.class))).thenReturn(paginatedQueryList);
        when(paginatedQueryList.stream()).thenReturn(Stream.of(other, older, newer, withoutNumber));

        // when
        Optional<Delivery> found = deliveriesRepository.findNewestByOrderNumber("store-1", "Acme", " zs/104518/2026 ");

        // then
        assertThat(found).containsSame(newer);
        ArgumentCaptor<DynamoDBQueryExpression<Delivery>> captured = ArgumentCaptor.forClass(DynamoDBQueryExpression.class);
        verify(dynamoDBMapper).query(eq(Delivery.class), captured.capture());
        DynamoDBQueryExpression<Delivery> expression = captured.getValue();
        assertThat(expression.getFilterExpression()).isEqualTo("provider = :provider");
        assertThat(expression.getExpressionAttributeValues().get(":provider").getS()).isEqualTo("Acme");
        assertThat(expression.getProjectionExpression()).isEqualTo("storeId, deliveryId, externalDeliveryId, orderedAt");
        assertThat(expression.isConsistentRead()).isTrue();
    }

    private static Delivery delivery(String orderNumber, LocalDateTime orderedAt) {
        Delivery delivery = new Delivery("store-1", orderNumber, "Acme");
        delivery.setOrderedAt(orderedAt);
        return delivery;
    }
}
