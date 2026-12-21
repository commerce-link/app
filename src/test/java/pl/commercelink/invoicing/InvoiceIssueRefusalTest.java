package pl.commercelink.invoicing;

import org.junit.jupiter.api.Test;
import pl.commercelink.documents.Document;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.orders.BillingDetails;
import pl.commercelink.orders.Order;
import pl.commercelink.orders.OrderItem;
import pl.commercelink.orders.OrderStatus;
import pl.commercelink.stores.IntegrationType;
import pl.commercelink.stores.Store;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class InvoiceIssueRefusalTest {

    @Test
    void aConsumerOrderGetsItsPersonalInvoiceToTheReceiptOrInsteadOfOne() {
        // given
        Order withReceipt = consumerOrder();
        withReceipt.addDocument(new Document("order-1:R1", "PAR/1", null, DocumentType.Receipt));

        // when
        Optional<InvoiceIssueRefusal> instead = refusal(consumerOrder(), storeWithInvoicing(), List.of(), false);
        Optional<InvoiceIssueRefusal> toEReceipt = refusal(withReceipt, storeWithInvoicing(), List.of(), true);

        // then
        assertThat(instead).isEmpty();
        assertThat(toEReceipt).isEmpty();
    }

    @Test
    void noSecondPersonalInvoice() {
        // given
        Order order = consumerOrder();
        order.addDocument(new Document("inv-1", "FV/1", null, DocumentType.InvoicePersonal));

        // when
        Optional<InvoiceIssueRefusal> refusal = refusal(order, storeWithInvoicing(), List.of(), false);

        // then
        assertThat(refusal).contains(InvoiceIssueRefusal.NOT_ISSUABLE);
    }

    @Test
    void noPersonalInvoiceInsteadOfAnEReceiptThatIsOnItsWay() {
        // when
        Optional<InvoiceIssueRefusal> refusal = refusal(consumerOrder(), storeWithInvoicing(), List.of(), true);

        // then
        assertThat(refusal).contains(InvoiceIssueRefusal.RECEIPT_ON_ITS_WAY);
        assertThat(refusal.get().isShownInMenu()).isFalse();
    }

    @Test
    void aStoreWithoutAnInvoicingSystemHidesThePersonalInvoiceAndGreysTheBusinessOnes() {
        // given
        Order business = consumerOrder();
        business.getBillingDetails().setTaxId("5250000000");
        business.getBillingDetails().setCompanyName("Acme");

        // when
        Optional<InvoiceIssueRefusal> personal = refusal(consumerOrder(), new Store(), List.of(), false);
        Optional<InvoiceIssueRefusal> vat = InvoiceIssueRefusal.of(business, DocumentType.InvoiceVat, new Store(),
                List.of(), false);

        // then: both say the same, only the consumer's entry would be a dead one on every order
        assertThat(personal).contains(InvoiceIssueRefusal.NO_INVOICING_SYSTEM_FOR_PERSONAL);
        assertThat(personal.get().isShownInMenu()).isFalse();
        assertThat(vat).contains(InvoiceIssueRefusal.NO_INVOICING_SYSTEM);
        assertThat(vat.get().isShownInMenu()).isTrue();
        assertThat(vat.get().getMessageKey()).isEqualTo(personal.get().getMessageKey());
    }

    @Test
    void incompleteBillingDetailsAndAReturnStayInTheMenuWithTheirReason() {
        // given
        Order withoutEmail = consumerOrder();
        withoutEmail.getBillingDetails().setEmail(null);
        OrderItem returned = new OrderItem();
        returned.markAsReturned();

        // when
        Optional<InvoiceIssueRefusal> billing = refusal(withoutEmail, storeWithInvoicing(), List.of(), false);
        Optional<InvoiceIssueRefusal> afterReturn = refusal(consumerOrder(), storeWithInvoicing(), List.of(returned), false);

        // then
        assertThat(billing).contains(InvoiceIssueRefusal.BILLING_INCOMPLETE);
        assertThat(afterReturn).contains(InvoiceIssueRefusal.PERSONAL_AFTER_RETURN);
        assertThat(billing.get().isShownInMenu()).isTrue();
        assertThat(afterReturn.get().isShownInMenu()).isTrue();
    }

    private static Optional<InvoiceIssueRefusal> refusal(Order order, Store store, List<OrderItem> items,
                                                         boolean receiptAttemptOwnsSale) {
        return InvoiceIssueRefusal.of(order, DocumentType.InvoicePersonal, store, items, receiptAttemptOwnsSale);
    }

    private static Store storeWithInvoicing() {
        Store store = new Store();
        store.setConfigurationValue(IntegrationType.INVOICING_PROVIDER, "invoicing-dev");
        return store;
    }

    private static Order consumerOrder() {
        Order order = new Order("store-1");
        order.setOrderId("order-1");
        order.setStatus(OrderStatus.Delivered);
        BillingDetails billing = new BillingDetails();
        billing.setName("Anna");
        billing.setEmail("anna@example.pl");
        billing.setStreetAndNumber("Polna 1");
        billing.setPostalCode("00-001");
        billing.setCity("Warszawa");
        billing.setCountry("PL");
        order.setBillingDetails(billing);
        return order;
    }
}
