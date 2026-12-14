package pl.commercelink.orders.event;

import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The details of an {@link OrderEvent#AUTOMATED_SUPPLIER_ALLOCATION} event: one line per allocated item, kept as
 * data so the order page words it in the viewer's language.
 */
public final class AutomatedSupplierAllocationDetails {

    private static final String LINE_SEPARATOR = "\n";
    private static final String FIELD_SEPARATOR = "\t";
    private static final int FIELDS = 5;

    private AutomatedSupplierAllocationDetails() {
    }

    /** price and profit: gross PLN per unit, to the grosz; the page formats them for the viewer. */
    public record Line(String item, int qty, String supplier, BigDecimal price, BigDecimal profit) {

        public Line {
            price = price.setScale(2, RoundingMode.HALF_UP);
            profit = profit.setScale(2, RoundingMode.HALF_UP);
        }

        public static Line of(String item, int qty, String supplier, double price, double profit) {
            return new Line(item, qty, supplier, BigDecimal.valueOf(price), BigDecimal.valueOf(profit));
        }
    }

    public static String encode(List<Line> lines) {
        return lines.stream()
                .map(line -> String.join(FIELD_SEPARATOR, clean(line.item()), String.valueOf(line.qty()),
                        clean(line.supplier()), line.price().toPlainString(), line.profit().toPlainString()))
                .collect(Collectors.joining(LINE_SEPARATOR));
    }

    public static List<Line> decode(String details) {
        if (StringUtils.isBlank(details)) {
            return List.of();
        }
        return Arrays.stream(details.split(LINE_SEPARATOR))
                .map(line -> line.split(FIELD_SEPARATOR, -1))
                .filter(fields -> fields.length == FIELDS)
                .map(AutomatedSupplierAllocationDetails::lineOf)
                .flatMap(Optional::stream)
                .toList();
    }

    private static Optional<Line> lineOf(String[] fields) {
        try {
            return Optional.of(new Line(fields[0], Integer.parseInt(fields[1]), fields[2],
                    new BigDecimal(fields[3]), new BigDecimal(fields[4])));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    // a name carrying a separator would break the line apart
    private static String clean(String value) {
        return StringUtils.defaultString(value).replace(FIELD_SEPARATOR, " ").replace(LINE_SEPARATOR, " ");
    }
}
