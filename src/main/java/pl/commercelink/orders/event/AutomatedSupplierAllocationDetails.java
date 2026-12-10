package pl.commercelink.orders.event;

import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.List;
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

    /** price and profit: gross PLN per unit, already formatted. */
    public record Line(String item, String qty, String supplier, String price, String profit) {
    }

    public static String encode(List<Line> lines) {
        return lines.stream()
                .map(line -> String.join(FIELD_SEPARATOR, clean(line.item()), clean(line.qty()), clean(line.supplier()),
                        clean(line.price()), clean(line.profit())))
                .collect(Collectors.joining(LINE_SEPARATOR));
    }

    public static List<Line> decode(String details) {
        if (StringUtils.isBlank(details)) {
            return List.of();
        }
        return Arrays.stream(details.split(LINE_SEPARATOR))
                .map(line -> line.split(FIELD_SEPARATOR, -1))
                .filter(fields -> fields.length == FIELDS)
                .map(fields -> new Line(fields[0], fields[1], fields[2], fields[3], fields[4]))
                .toList();
    }

    // a name carrying a separator would break the line apart
    private static String clean(String value) {
        return StringUtils.defaultString(value).replace(FIELD_SEPARATOR, " ").replace(LINE_SEPARATOR, " ");
    }
}
