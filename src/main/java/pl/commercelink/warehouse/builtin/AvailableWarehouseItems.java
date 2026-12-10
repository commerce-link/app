package pl.commercelink.warehouse.builtin;

import org.apache.commons.lang3.StringUtils;
import pl.commercelink.externaloffers.OfferEans;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What "Assign from warehouse" offers for an order line: the stock of the line's category, plus the stock carrying one
 * of the line's EANs in any category, listed first. Categories are compared by name, and a line's name can differ from
 * the warehouse's (an order imported before both were named alike, a category typed by hand), so the EAN still finds
 * the goods.
 */
final class AvailableWarehouseItems {

    // the separator of an order item's sku, as ResolvedOffer.sku() writes it
    private static final String ALTERNATIVE_CODES = ":";

    private AvailableWarehouseItems() {
    }

    /**
     * @param category the line's category; blank keeps every item
     * @param codes    the line's sku: codes of the same goods joined with ":"; those without the format of an EAN
     *                 match nothing
     */
    static List<AvailableWarehouseItemDto> select(List<WarehouseItem> items, String category, String codes) {
        Set<String> eans = eansOf(codes);
        List<AvailableWarehouseItemDto> sameEan = new ArrayList<>();
        List<AvailableWarehouseItemDto> inCategory = new ArrayList<>();
        for (WarehouseItem item : items) {
            String ean = OfferEans.unifyValid(item.getEan());
            if (ean != null && eans.contains(ean)) {
                sameEan.add(AvailableWarehouseItemDto.from(item, true));
            } else if (StringUtils.isBlank(category) || category.equals(item.getCategory())) {
                inCategory.add(AvailableWarehouseItemDto.from(item, false));
            }
        }
        sameEan.addAll(inCategory);
        return sameEan;
    }

    private static Set<String> eansOf(String codes) {
        if (StringUtils.isBlank(codes)) {
            return Set.of();
        }
        return Arrays.stream(codes.split(ALTERNATIVE_CODES))
                .map(OfferEans::unifyValid)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }
}
