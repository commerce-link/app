package pl.commercelink.warehouse.builtin;

import org.junit.jupiter.api.Test;
import pl.commercelink.orders.FulfilmentStatus;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class AvailableWarehouseItemsTest {

    private static WarehouseItem item(String id, String category, String ean) {
        WarehouseItem item = new WarehouseItem("store-1", "d-1", category, "Name " + id, ean, "MFN-" + id, 100.0, 1);
        item.setItemId(id);
        item.setStatus(FulfilmentStatus.Delivered);
        return item;
    }

    @Test
    void keepsOnlyTheCategoryWhenNoCodesAreGiven() {
        // given
        List<WarehouseItem> items = List.of(item("w1", "Dysk", "5901111111111"), item("w2", "Pamięć", "5902222222222"));

        // when
        List<AvailableWarehouseItemDto> result = AvailableWarehouseItems.select(items, "Dysk", "");

        // then
        assertThat(result).extracting(AvailableWarehouseItemDto::itemId, AvailableWarehouseItemDto::sameEan)
                .containsExactly(tuple("w1", false));
    }

    @Test
    void addsItemsWithTheSameEanFromOtherCategoriesFirst() {
        // given
        List<WarehouseItem> items = List.of(item("w1", "Dysk", "5901111111111"), item("w2", "Inne", "8806094215038"));

        // when
        List<AvailableWarehouseItemDto> elsewhere = AvailableWarehouseItems.select(items, "Urządzenia SSD", "8806094215038");
        List<AvailableWarehouseItemDto> withCategory = AvailableWarehouseItems.select(items, "Dysk", "8806094215038");

        // then
        assertThat(elsewhere).extracting(AvailableWarehouseItemDto::itemId, AvailableWarehouseItemDto::sameEan)
                .containsExactly(tuple("w2", true));
        assertThat(withCategory).extracting(AvailableWarehouseItemDto::itemId, AvailableWarehouseItemDto::sameEan)
                .containsExactly(tuple("w2", true), tuple("w1", false));
    }

    @Test
    void anItemInTheCategoryWithTheSameEanAppearsOnceMarked() {
        // given
        List<WarehouseItem> items = List.of(item("w1", "Dysk", "8806094215038"));

        // when
        List<AvailableWarehouseItemDto> result = AvailableWarehouseItems.select(items, "Dysk", "8806094215038");

        // then
        assertThat(result).extracting(AvailableWarehouseItemDto::itemId, AvailableWarehouseItemDto::sameEan)
                .containsExactly(tuple("w1", true));
    }

    @Test
    void matchesEveryCodeOfASkuWithAlternatives() {
        // given
        List<WarehouseItem> items = List.of(item("w1", "Inne", "5901111111111"), item("w2", "Inne", "8806094215038"),
                item("w3", "Inne", "5903333333333"));

        // when
        List<AvailableWarehouseItemDto> result = AvailableWarehouseItems.select(items, "Dysk", "5901111111111:8806094215038");

        // then
        assertThat(result).extracting(AvailableWarehouseItemDto::itemId, AvailableWarehouseItemDto::sameEan)
                .containsExactly(tuple("w1", true), tuple("w2", true));
    }

    @Test
    void aUpcMatchesItsEan13Form() {
        // given
        List<WarehouseItem> upcInStock = List.of(item("w1", "Inne", "012345678905"));
        List<WarehouseItem> ean13InStock = List.of(item("w2", "Inne", "0012345678905"));

        // when
        List<AvailableWarehouseItemDto> upc = AvailableWarehouseItems.select(upcInStock, "Dysk", "0012345678905");
        List<AvailableWarehouseItemDto> ean13 = AvailableWarehouseItems.select(ean13InStock, "Dysk", "012345678905");

        // then
        assertThat(upc).extracting(AvailableWarehouseItemDto::sameEan).containsExactly(true);
        assertThat(ean13).extracting(AvailableWarehouseItemDto::sameEan).containsExactly(true);
    }

    @Test
    void anItemWithoutAnEanIsNeverTheSameEan() {
        // given
        List<WarehouseItem> items = List.of(item("w1", "Dysk", null), item("w2", "Dysk", ""),
                item("w3", "Inne", null), item("w4", "Inne", " "));

        // when
        List<AvailableWarehouseItemDto> result = AvailableWarehouseItems.select(items, "Dysk", "8806094215038");

        // then
        assertThat(result).extracting(AvailableWarehouseItemDto::itemId, AvailableWarehouseItemDto::sameEan)
                .containsExactly(tuple("w1", false), tuple("w2", false));
    }

    @Test
    void aCodeThatIsNotAnEanMatchesNothing() {
        // given
        List<WarehouseItem> items = List.of(item("w1", "Dysk", "5901111111111"), item("w2", "Inne", "MZ-V9P2T0BW"));

        // when
        List<AvailableWarehouseItemDto> byManufacturerCode = AvailableWarehouseItems.select(items, "Dysk", "MZ-V9P2T0BW");
        List<AvailableWarehouseItemDto> bySet = AvailableWarehouseItems.select(items, "Dysk", "#set-1");

        // then
        assertThat(byManufacturerCode).extracting(AvailableWarehouseItemDto::itemId, AvailableWarehouseItemDto::sameEan)
                .containsExactly(tuple("w1", false));
        assertThat(bySet).extracting(AvailableWarehouseItemDto::itemId, AvailableWarehouseItemDto::sameEan)
                .containsExactly(tuple("w1", false));
    }

    @Test
    void aBlankCategoryWithCodesKeepsEverythingAndPutsTheSameEanFirst() {
        // given
        List<WarehouseItem> items = List.of(item("w1", "Dysk", "5901111111111"), item("w2", "Inne", "8806094215038"));

        // when
        List<AvailableWarehouseItemDto> result = AvailableWarehouseItems.select(items, "", "8806094215038");

        // then
        assertThat(result).extracting(AvailableWarehouseItemDto::itemId, AvailableWarehouseItemDto::sameEan)
                .containsExactly(tuple("w2", true), tuple("w1", false));
    }
}
