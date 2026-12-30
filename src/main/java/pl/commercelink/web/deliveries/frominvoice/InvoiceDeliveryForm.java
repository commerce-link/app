package pl.commercelink.web.deliveries.frominvoice;

import lombok.Getter;
import lombok.Setter;
import pl.commercelink.externaloffers.OfferEans;
import pl.commercelink.inventory.deliveries.InvoiceDeliveryLine;
import pl.commercelink.inventory.supplier.SupplierChoice;
import pl.commercelink.web.orders.Money;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.trimToEmpty;
import static org.apache.commons.lang3.StringUtils.trimToNull;
import static pl.commercelink.taxonomy.UnifiedProductIdentifiers.unifyMfn;

/**
 * The panel of "Utwórz dostawę z faktury". Numbers and the date arrive as text, so a value the browser let through
 * unreadable is reported at its field instead of answering HTTP 400.
 */
@Getter
@Setter
public class InvoiceDeliveryForm {

    private static final String P = "deliveries.fromInvoice.error.";
    private static final Pattern PLAIN_NUMBER = Pattern.compile("-?\\d{1,9}(\\.\\d{1,6})?");
    private static final int MAX_QTY = 100_000;

    private String supplier;
    private String customSupplier;
    private String externalDeliveryId;
    // the delivery with the same order number the operator said this one is separate from
    private String confirmedDeliveryId;
    private String estimatedDeliveryAt;
    private String tax;
    private String paymentTerms;
    private List<Line> lines = new ArrayList<>();

    @Getter
    @Setter
    public static class Line {
        private String role;
        private String ean;
        private String mfn;
        private String name;
        private String qty;
        private String unitCost;

        public InvoiceLineRole roleOrNull() {
            return InvoiceLineRole.of(role);
        }

        Integer qtyOrNull() {
            try {
                return Integer.valueOf(trimToEmpty(qty));
            } catch (NumberFormatException e) {
                return null;
            }
        }

        Double unitCostOrNull() {
            return number(unitCost);
        }

        boolean counts() {
            InvoiceLineRole role = roleOrNull();
            return role != null && role != InvoiceLineRole.SKIP;
        }
    }

    /** Field ids of the page (the error summary links to them) to message keys, in page order. */
    public record Errors(Map<String, String> messages, Map<String, Object[]> arguments) {
        public boolean isEmpty() {
            return messages.isEmpty();
        }

        public boolean has(String field) {
            return messages.containsKey(field);
        }

        /** The field a refused supplier is reported at: the select, or the typed name of "Inny dostawca". */
        public String supplierField() {
            return has("supplier") ? "supplier" : has("supplier-custom") ? "supplier-custom" : null;
        }

        private void add(String field, String key, Object... args) {
            messages.putIfAbsent(field, key);
            arguments.putIfAbsent(field, args);
        }
    }

    /** sameNumberDeliveryId: the supplier's delivery already having this order number, or null. */
    public Errors validate(SupplierChoice.Resolution chosenSupplier, String sameNumberDeliveryId) {
        Errors errors = new Errors(new LinkedHashMap<>(), new HashMap<>());
        if (!chosenSupplier.accepted()) {
            errors.add(SupplierChoice.CUSTOM.equals(supplier) ? "supplier-custom" : "supplier",
                    chosenSupplier.errorCode(), chosenSupplier.errorArgs() == null ? new Object[0] : chosenSupplier.errorArgs());
        }
        if (isBlank(externalDeliveryId)) {
            errors.add("externalDeliveryId", "deliveries.create.error.orderNumber");
        }
        if (sameNumberDeliveryId != null && !sameNumberDeliveryId.equals(confirmedDeliveryId)) {
            errors.add("confirmedDeliveryId", P + "sameNumber");
        }
        if (isBlank(estimatedDeliveryAt)) {
            errors.add("estimatedDeliveryAt", "deliveries.create.error.deliveryDate");
        } else if (deliveryDate() == null) {
            errors.add("estimatedDeliveryAt", "deliveries.create.error.date");
        }
        Double taxValue = number(tax);
        if (taxValue == null) {
            errors.add("tax", "deliveries.create.error.number");
        } else if (taxValue < 1) {
            errors.add("tax", "deliveries.create.error.tax");
        }
        Integer terms = paymentTermsOrNull();
        if (terms == null) {
            errors.add("paymentTerms", "deliveries.create.error.number");
        } else if (terms < 0) {
            errors.add("paymentTerms", "deliveries.create.error.notNegative");
        }

        Map<String, Integer> lineOfEan = new HashMap<>();
        boolean anyProduct = false;
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            int no = i + 1;
            InvoiceLineRole role = line.roleOrNull();
            if (role == null) {
                errors.add("line-" + i + "-role", P + "role", no);
                continue;
            }
            if (role == InvoiceLineRole.SKIP) {
                continue;
            }
            if (role == InvoiceLineRole.PRODUCT) {
                anyProduct = true;
                String ean = OfferEans.unifyValid(line.getEan());
                if (isBlank(line.getEan())) {
                    errors.add("line-" + i + "-ean", P + "ean.required", no);
                } else if (ean == null) {
                    errors.add("line-" + i + "-ean", P + "ean.invalid", no);
                } else {
                    Integer other = lineOfEan.putIfAbsent(ean, no);
                    if (other != null) {
                        errors.add("line-" + i + "-ean", P + "ean.repeated", no, other);
                    }
                }
                if (isBlank(line.getMfn())) {
                    errors.add("line-" + i + "-mfn", P + "mfn", no);
                }
            }
            Integer qty = line.qtyOrNull();
            if (qty == null || qty < 1 || qty > MAX_QTY) {
                errors.add("line-" + i + "-qty", P + "qty", no);
            }
            Double cost = line.unitCostOrNull();
            if (cost == null || cost < 0) {
                errors.add("line-" + i + "-cost", P + "cost", no);
            }
        }
        if (!anyProduct && lines.stream().allMatch(line -> line.roleOrNull() != null)) {
            errors.add("lines", P + "noProduct");
        }
        return errors;
    }

    /** This and the values below are read only after validate() found no errors. */
    public LocalDate deliveryDate() {
        try {
            return LocalDate.parse(trimToEmpty(estimatedDeliveryAt));
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    public double taxValue() {
        return number(tax);
    }

    public int paymentTermsValue() {
        return paymentTermsOrNull();
    }

    public List<InvoiceDeliveryLine> products() {
        return lines.stream()
                .filter(line -> line.roleOrNull() == InvoiceLineRole.PRODUCT)
                .map(line -> new InvoiceDeliveryLine(trimToEmpty(line.getName()), OfferEans.unifyValid(line.getEan()),
                        unifyMfn(trimToNull(line.getMfn())), line.qtyOrNull(), Money.round(line.unitCostOrNull())))
                .toList();
    }

    public double totalOf(InvoiceLineRole role) {
        return Money.round(lines.stream()
                .filter(line -> line.roleOrNull() == role)
                .mapToDouble(line -> line.qtyOrNull() * line.unitCostOrNull())
                .sum());
    }

    private Integer paymentTermsOrNull() {
        try {
            return Integer.valueOf(trimToEmpty(paymentTerms));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Double number(String text) {
        try {
            String plain = trimToEmpty(text).replace(',', '.').replace("\u00a0", "").replace(" ", "");
            // parseDouble alone also reads "1e5", "0x1p3" and "10d"
            return PLAIN_NUMBER.matcher(plain).matches() ? Double.valueOf(plain) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
