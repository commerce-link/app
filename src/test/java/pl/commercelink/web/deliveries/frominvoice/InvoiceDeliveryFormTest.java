package pl.commercelink.web.deliveries.frominvoice;

import org.junit.jupiter.api.Test;
import pl.commercelink.inventory.deliveries.InvoiceDeliveryLine;
import pl.commercelink.inventory.supplier.SupplierChoice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

class InvoiceDeliveryFormTest {

    private static final SupplierChoice.Resolution SUPPLIER = new SupplierChoice.Resolution("Acme", null, null);

    private static final String EAN = "5901234123457";

    @Test
    void completeFormHasNoErrors() {
        // given
        InvoiceDeliveryForm form = header();
        form.getLines().add(line("PRODUCT", EAN, "MON-1", "3", "410,50"));
        form.getLines().add(line("SHIPPING", null, null, "1", "15"));
        form.getLines().add(line("PAYMENT", null, null, "1", "5"));
        form.getLines().add(line("SKIP", null, null, "", ""));

        // when
        InvoiceDeliveryForm.Errors errors = form.validate(SUPPLIER, null);

        // then
        assertThat(errors.isEmpty()).isTrue();
        assertThat(form.products()).containsExactly(new InvoiceDeliveryLine("Monitor", EAN, "MON-1", 3, 410.5));
        assertThat(form.totalOf(InvoiceLineRole.SHIPPING)).isEqualTo(15);
        assertThat(form.totalOf(InvoiceLineRole.PAYMENT)).isEqualTo(5);
    }

    @Test
    void lineWithoutDecisionBlocksTheSave() {
        // given
        InvoiceDeliveryForm form = header();
        form.getLines().add(line("PRODUCT", EAN, "MON-1", "1", "10"));
        form.getLines().add(line("", null, null, "1", "10"));

        // when
        InvoiceDeliveryForm.Errors errors = form.validate(SUPPLIER, null);

        // then
        assertThat(errors.messages()).containsOnlyKeys("line-1-role");
        assertThat(errors.arguments().get("line-1-role")).containsExactly(2);
    }

    @Test
    void productNeedsEanAndManufacturerCode() {
        // given
        InvoiceDeliveryForm form = header();
        form.getLines().add(line("PRODUCT", "", "", "1", "10"));
        form.getLines().add(line("PRODUCT", "ABC-123", "X", "1", "10"));

        // when
        InvoiceDeliveryForm.Errors errors = form.validate(SUPPLIER, null);

        // then
        assertThat(errors.messages())
                .containsEntry("line-0-ean", "deliveries.fromInvoice.error.ean.required")
                .containsEntry("line-0-mfn", "deliveries.fromInvoice.error.mfn")
                .containsEntry("line-1-ean", "deliveries.fromInvoice.error.ean.invalid");
    }

    @Test
    void sameEanOnTwoLinesNamesBothLines() {
        // given
        InvoiceDeliveryForm form = header();
        form.getLines().add(line("PRODUCT", EAN, "MON-1", "1", "10"));
        form.getLines().add(line("PRODUCT", " " + EAN + " ", "MON-2", "2", "11"));

        // when
        InvoiceDeliveryForm.Errors errors = form.validate(SUPPLIER, null);

        // then
        assertThat(errors.messages()).containsOnlyKeys("line-1-ean");
        assertThat(errors.arguments().get("line-1-ean")).containsExactly(2, 1);
    }

    @Test
    void quantityAndPriceMustBeReadable() {
        // given
        InvoiceDeliveryForm form = header();
        form.getLines().add(line("PRODUCT", EAN, "MON-1", "0", "-1"));
        form.getLines().add(line("SHIPPING", null, null, "1,5", "abc"));

        // when
        InvoiceDeliveryForm.Errors errors = form.validate(SUPPLIER, null);

        // then
        assertThat(errors.messages()).containsOnlyKeys("line-0-qty", "line-0-cost", "line-1-qty", "line-1-cost");
    }

    @Test
    void numbersInOtherNotationsAreNotRead() {
        // given
        InvoiceDeliveryForm form = header();
        form.getLines().add(line("PRODUCT", EAN, "MON-1", "1", "1e5"));
        form.getLines().add(line("SHIPPING", null, null, "1000000", "10d"));

        // when
        InvoiceDeliveryForm.Errors errors = form.validate(SUPPLIER, null);

        // then
        assertThat(errors.messages()).containsOnlyKeys("line-0-cost", "line-1-qty", "line-1-cost");
    }

    @Test
    void invoiceOfCostsOnlyIsRefused() {
        // given
        InvoiceDeliveryForm form = header();
        form.getLines().add(line("SHIPPING", null, null, "1", "15"));
        form.getLines().add(line("SKIP", null, null, "1", "15"));

        // when
        InvoiceDeliveryForm.Errors errors = form.validate(SUPPLIER, null);

        // then
        assertThat(errors.messages()).containsOnlyKeys("lines");
    }

    @Test
    void headerFieldsAreRequired() {
        // given
        InvoiceDeliveryForm form = new InvoiceDeliveryForm();
        form.setEstimatedDeliveryAt("12.01.2027");
        form.setTax("0.5");
        form.setPaymentTerms("-1");
        form.getLines().add(line("PRODUCT", EAN, "MON-1", "1", "10"));

        // when
        InvoiceDeliveryForm.Errors errors = form.validate(SUPPLIER, null);

        // then
        assertThat(errors.messages())
                .containsEntry("externalDeliveryId", "deliveries.create.error.orderNumber")
                .containsEntry("estimatedDeliveryAt", "deliveries.create.error.date")
                .containsEntry("tax", "deliveries.create.error.tax")
                .containsEntry("paymentTerms", "deliveries.create.error.notNegative");
    }

    @Test
    void sameOrderNumberNeedsTheConfirmationOfThatDelivery() {
        // given
        InvoiceDeliveryForm form = header();
        form.getLines().add(line("PRODUCT", EAN, "MON-1", "1", "10"));

        // when / then
        assertThat(form.validate(SUPPLIER, "delivery-1").messages())
                .containsExactly(entry("confirmedDeliveryId", "deliveries.fromInvoice.error.sameNumber"));
        form.setConfirmedDeliveryId("delivery-other");
        assertThat(form.validate(SUPPLIER, "delivery-1").isEmpty()).isFalse();
        form.setConfirmedDeliveryId("delivery-1");
        assertThat(form.validate(SUPPLIER, "delivery-1").isEmpty()).isTrue();
    }

    private static InvoiceDeliveryForm header() {
        InvoiceDeliveryForm form = new InvoiceDeliveryForm();
        form.setExternalDeliveryId("ZAM/7");
        form.setEstimatedDeliveryAt("2027-01-12");
        form.setTax("1.23");
        form.setPaymentTerms("14");
        return form;
    }

    private static InvoiceDeliveryForm.Line line(String role, String ean, String mfn, String qty, String unitCost) {
        InvoiceDeliveryForm.Line line = new InvoiceDeliveryForm.Line();
        line.setRole(role);
        line.setEan(ean);
        line.setMfn(mfn);
        line.setName("Monitor");
        line.setQty(qty);
        line.setUnitCost(unitCost);
        return line;
    }
}
