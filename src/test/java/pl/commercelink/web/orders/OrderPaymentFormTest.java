package pl.commercelink.web.orders;

import org.junit.jupiter.api.Test;
import pl.commercelink.documents.Document;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.orders.Order;
import pl.commercelink.orders.Payment;
import pl.commercelink.orders.PaymentDirection;
import pl.commercelink.payments.api.PaymentSource;
import pl.commercelink.receipts.ReceiptLock;

import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OrderPaymentFormTest {

    private static OrderPaymentForm posted(boolean pending, String amount, String fee, String date) {
        return posted(pending, false, amount, fee, date);
    }

    private static OrderPaymentForm posted(boolean pending, boolean refund, String amount, String fee, String date) {
        return new OrderPaymentForm("o-1", 1, "v", pending, refund, PaymentSource.BankTransfer, " Jan ", amount, fee, "",
                " OP-1 ", date, null, null, null, null, null, null);
    }

    private static Payment refund(double amount) {
        return new Payment("ZW/1", "Jan", PaymentSource.BankTransfer, PaymentDirection.Outgoing, amount, 0, null, null);
    }

    @Test
    void aNegativeIncomingPaymentIsAFieldError() {
        // when
        Map<String, String> found = posted(false, "-20", null, null).validate();

        // then
        assertThat(found).containsEntry("payment-1-amount", "order.payments.error.negative");
        assertThat(posted(false, true, "-20", null, null).validate()).isEmpty();
    }

    @Test
    void aRefundTypedWithoutASignIsStoredNegative() {
        // given
        Payment saved = refund(-100);
        OrderPaymentForm unsigned = posted(false, true, "50", null, null);
        OrderPaymentForm signed = posted(false, true, "-50", null, null);

        // when
        Payment fromUnsigned = unsigned.toPayment(saved);
        Payment fromSigned = signed.toPayment(saved);

        // then
        assertThat(unsigned.validate()).isEmpty();
        assertThat(fromUnsigned.getAmount()).isEqualTo(-50.0);
        assertThat(fromSigned.getAmount()).isEqualTo(-50.0);
        assertThat(fromUnsigned.getAppliedAmount()).isEqualTo(-50.0);
        assertThat(fromUnsigned.getDirection()).isEqualTo(PaymentDirection.Outgoing);
    }

    @Test
    void aRefundIsShownWithoutASignInTheField() {
        // when
        OrderPaymentForm typedNegative = OrderPaymentForm.of("o-1", 0, refund(-50));
        OrderPaymentForm storedPositive = OrderPaymentForm.of("o-1", 0, refund(50));
        OrderPaymentForm incoming = OrderPaymentForm.of("o-1", 0, Payment.bankTransfer("R", "J", 50));

        // then
        assertThat(typedNegative.amount()).isEqualTo("50.00");
        assertThat(storedPositive.amount()).isEqualTo("50.00");
        assertThat(typedNegative.refund()).isTrue();
        assertThat(typedNegative.amountLabelKey()).isEqualTo("order.payments.refund.amount");
        assertThat(incoming.refund()).isFalse();
        assertThat(incoming.amountLabelKey()).isEqualTo("order.payment.amount");
    }

    @Test
    void aSettledPaymentNeedsAnAmountOtherThanZeroAndThePendingOneMayKeepZero() {
        // then
        assertThat(posted(false, "0", null, null).validate())
                .containsEntry("payment-1-amount", "order.payments.error.amount.zero");
        assertThat(posted(false, "", null, null).validate())
                .containsEntry("payment-1-amount", "order.payments.error.amount.zero");
        assertThat(posted(false, "abc", null, null).validate())
                .containsEntry("payment-1-amount", "order.payments.error.amount");
        assertThat(posted(true, "0", null, null).validate()).isEmpty();
    }

    @Test
    void aFeeIsZeroOrMoreAndADateComesFromTheCalendar() {
        // then
        assertThat(posted(false, "10", "-1", null).validate()).containsEntry("payment-1-fee", "order.payments.error.fee");
        assertThat(posted(false, "10", "x", null).validate()).containsEntry("payment-1-fee", "order.payments.error.fee");
        assertThat(posted(false, "10", "20.09.2026", "20.09.2026").validate())
                .containsEntry("payment-1-bankTransactionDate", "order.payments.error.date");
        assertThat(posted(false, "10", "0", "2026-09-20").validate()).isEmpty();
    }

    @Test
    void aPaymentWithoutAMethodIsRefused() {
        // given
        OrderPaymentForm form = new OrderPaymentForm("o-1", 0, "v", true, false, null, null, "0", null, null, null,
                null, null, null, null, null, null, null);

        // then
        assertThat(form.validate()).containsEntry("payment-0-source", "order.payments.error.source");
    }

    @Test
    void thePostedPaymentKeepsTheSavedDirectionAndStoresBlankTextAsNothing() {
        // given
        Payment saved = refund(-100);

        // when
        Payment payment = posted(false, true, "120,5", "1.25", "2026-09-20").toPayment(saved);

        // then
        assertThat(payment.getDirection()).isEqualTo(PaymentDirection.Outgoing);
        assertThat(payment.getAmount()).isEqualTo(-120.5);
        assertThat(payment.getFee()).isEqualTo(1.25);
        assertThat(payment.getName()).isEqualTo("Jan");
        assertThat(payment.getReferenceNo()).isNull();
        assertThat(payment.getBankTransactionNo()).isEqualTo("OP-1");
        assertThat(payment.getBankTransactionDate()).isEqualTo(LocalDate.of(2026, 9, 20));
    }

    @Test
    void theFormShowsTheSavedPaymentAndItsVersionFollowsEveryShownField() {
        // given
        Payment payment = new Payment("REF-1", "Jan", PaymentSource.Card, 500, 2.5);
        payment.setBankTransactionDate(LocalDate.of(2026, 9, 20));

        // when
        OrderPaymentForm form = OrderPaymentForm.of("o-1", 2, payment);
        String before = OrderPaymentForm.version(payment);
        payment.setBankTransactionNo("OP-2");

        // then
        assertThat(form.amount()).isEqualTo("500.00");
        assertThat(form.fee()).isEqualTo("2.50");
        assertThat(form.bankTransactionDate()).isEqualTo("2026-09-20");
        assertThat(form.number()).isEqualTo(3);
        assertThat(form.dialogId()).isEqualTo("payment-dialog-2");
        assertThat(form.field("amount")).isEqualTo("payment-2-amount");
        assertThat(form.pending()).isFalse();
        assertThat(form.version()).isEqualTo(before);
        assertThat(OrderPaymentForm.version(payment)).isNotEqualTo(before);
    }

    @Test
    void anUntouchedFormSavesThePaymentAsItWas() {
        // given: a blank text and no text are the same payment, and a fee of 0 shows as an empty field
        Payment saved = new Payment("REF-1", "", PaymentSource.BankTransfer, PaymentDirection.Incoming, 100.1, 0, null, null);
        OrderPaymentForm form = OrderPaymentForm.of("o-1", 0, saved);

        // when
        Payment resaved = form.toPayment(saved);

        // then
        assertThat(form.fee()).isNull();
        assertThat(form.amount()).isEqualTo("100.10");
        assertThat(form.validate()).isEmpty();
        assertThat(OrderPaymentForm.version(resaved)).isEqualTo(OrderPaymentForm.version(saved));
    }

    @Test
    void amountsAreValidatedAndStoredToTheCent() {
        // given
        Payment saved = Payment.bankTransfer("REF-1", "Jan", 100);

        // when
        Payment stored = posted(false, "100,12", "0.5", null).toPayment(saved);

        // then
        assertThat(stored.getAmount()).isEqualTo(100.12);
        assertThat(stored.getFee()).isEqualTo(0.5);
        assertThat(posted(false, "100.125", "0.005", null).validate())
                .containsEntry("payment-1-amount", "order.payments.error.amount")
                .containsEntry("payment-1-fee", "order.payments.error.fee");
        assertThat(OrderPaymentForm.of("o-1", 0, new Payment("R", "J", PaymentSource.Card, 100.125, 0)).amount())
                .isEqualTo("100.13");
    }

    @Test
    void anAmountThatRoundsToZeroIsZeroForASettledPayment() {
        // then
        assertThat(posted(false, "1e-3", null, null).validate())
                .containsEntry("payment-1-amount", "order.payments.error.amount.zero");
        assertThat(posted(false, "1e-400", null, null).validate())
                .containsEntry("payment-1-amount", "order.payments.error.amount.zero");
        assertThat(posted(false, "1e-999999999", null, null).validate())
                .containsEntry("payment-1-amount", "order.payments.error.amount.zero");
        assertThat(posted(true, "4e-3", null, null).validate()).isEmpty();
        assertThat(posted(false, "5e-3", null, null).validate()).isEmpty();
    }

    @Test
    void anAmountOrFeeOutOfRangeIsAFieldErrorNotAFailure() {
        // then
        assertThat(posted(false, "1e400", "1e999999999", null).validate())
                .containsEntry("payment-1-amount", "order.payments.error.range")
                .containsEntry("payment-1-fee", "order.payments.error.range");
        assertThat(posted(false, "-10000000", "10000000", null).validate())
                .containsEntry("payment-1-amount", "order.payments.error.range")
                .containsEntry("payment-1-fee", "order.payments.error.range");
        assertThat(posted(false, "9999999.99", "9999999.99", null).validate()).isEmpty();
        assertThat(posted(false, "1e99999999999", null, null).validate())
                .containsEntry("payment-1-amount", "order.payments.error.amount");
    }

    private static OrderPaymentForm pendingPosted(String amount, String expectedAmount) {
        return new OrderPaymentForm("o-1", 0, "v", true, false, PaymentSource.BankTransfer, null, amount, null, null,
                null, null, null, null, null, null, expectedAmount, null);
    }

    @Test
    void aPendingPaymentKeepsTheAmountItWaitsForOrWaitsForTheRestWhenBlank() {
        // given
        Payment saved = new Payment(PaymentSource.BankTransfer);
        saved.setExpectedAmount(5000.0);

        // when
        OrderPaymentForm shown = OrderPaymentForm.of("o-1", 0, saved);
        Payment changed = pendingPosted("0", "6 000,50").toPayment(saved);
        Payment rest = pendingPosted("0", " ").toPayment(saved);
        Payment filled = pendingPosted("6000", "6000").toPayment(saved);

        // then
        assertThat(shown.expectedAmount()).isEqualTo("5000.00");
        assertThat(changed.getExpectedAmount()).isEqualTo(6000.5);
        assertThat(rest.getExpectedAmount()).isNull();
        assertThat(filled.getAmount()).isEqualTo(6000.0);
        assertThat(filled.getExpectedAmount()).isNull();
    }

    @Test
    void anExpectedAmountIsAboveZeroAndCheckedOnlyWhileThePaymentStaysPending() {
        // then
        assertThat(pendingPosted("0", "0").validate())
                .containsEntry("payment-0-expectedAmount", "order.payments.error.expected");
        assertThat(pendingPosted("0", "-5").validate())
                .containsEntry("payment-0-expectedAmount", "order.payments.error.expected");
        assertThat(pendingPosted("0", "1e400").validate())
                .containsEntry("payment-0-expectedAmount", "order.payments.error.range");
        assertThat(pendingPosted("100", "abc").validate()).isEmpty();
    }

    @Test
    void thePendingPaymentShowsAsPending() {
        // when
        OrderPaymentForm form = OrderPaymentForm.of("o-1", 0, new Payment(PaymentSource.CashOnDelivery));

        // then
        assertThat(form.pending()).isTrue();
        assertThat(form.amount()).isEqualTo("0.00");
        assertThat(form.source()).isEqualTo(PaymentSource.CashOnDelivery);
    }

    @Test
    void theMethodIsRefusedToChangeOnceTheSaleHasItsDocument() {
        // given
        Order withReceipt = new Order("store-1");
        withReceipt.addDocument(new Document("d-1", "PAR/1", null, DocumentType.Receipt));
        Order open = new Order("store-1");
        Payment saved = Payment.bankTransfer("REF-1", "Jan", 100);
        String locked = OrderPaymentForm.methodLockedKey(withReceipt, ReceiptLock.NONE);
        OrderPaymentForm card = new OrderPaymentForm("o-1", 0, "v", false, false, PaymentSource.Card, "Jan", "120", null,
                null, null, null, null, null, locked, null, null, null);
        OrderPaymentForm sameMethod = new OrderPaymentForm("o-1", 0, "v", false, false, PaymentSource.BankTransfer, "Jan",
                "120", null, null, null, null, null, null, locked, null, null, null);

        // when
        Map<String, String> refused = card.validate(saved);
        Payment kept = sameMethod.toPayment(saved);

        // then
        assertThat(locked).isEqualTo("order.payments.method.locked");
        assertThat(refused).containsEntry("payment-0-source", "order.payments.method.locked");
        assertThat(sameMethod.validate(saved)).isEmpty();
        assertThat(kept.getSource()).isEqualTo(PaymentSource.BankTransfer);
        assertThat(kept.getAmount()).isEqualTo(120.0);
        assertThat(OrderPaymentForm.methodLockedKey(open, ReceiptLock.ATTACHING))
                .isEqualTo("order.payments.method.locked.receiptAttaching");
        assertThat(OrderPaymentForm.methodLockedKey(open, ReceiptLock.ISSUING)).isEqualTo("order.payments.method.locked.receipt");
        assertThat(OrderPaymentForm.methodLockedKey(open, ReceiptLock.NONE)).isNull();
    }

    @Test
    void aRefundStoredPositiveWarnsThatPaidGoesDownByTwiceItsAmount() {
        // when
        OrderPaymentForm legacy = OrderPaymentForm.of("o-1", 0, refund(100));
        OrderPaymentForm negative = OrderPaymentForm.of("o-1", 0, refund(-100));
        OrderPaymentForm incoming = OrderPaymentForm.of("o-1", 0, Payment.bankTransfer("R", "J", 100));

        // then
        assertThat(legacy.positiveRefundShift()).isEqualTo("200,00");
        assertThat(negative.positiveRefundShift()).isNull();
        assertThat(incoming.positiveRefundShift()).isNull();
        assertThat(legacy.withErrors(Map.of()).positiveRefundShift()).isEqualTo("200,00");
    }

    @Test
    void aLockedMethodThatWasNeverSetDoesNotKeepTheAmountFromBeingCorrected() {
        // given: an old payment without a method on an order that has its receipt
        Payment saved = new Payment("REF-1", "Jan", null, 100, 0);
        OrderPaymentForm posted = new OrderPaymentForm("o-1", 0, "v", false, false, null, "Jan", "120", null, null,
                null, null, null, null, "order.payments.method.locked", null, null, null);

        // when
        Map<String, String> found = posted.validate(saved);
        Payment stored = posted.toPayment(saved);

        // then
        assertThat(found).isEmpty();
        assertThat(stored.getAmount()).isEqualTo(120.0);
        assertThat(stored.getSource()).isNull();
    }
}
