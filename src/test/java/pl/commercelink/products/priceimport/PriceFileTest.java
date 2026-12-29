package pl.commercelink.products.priceimport;

import org.junit.jupiter.api.Test;
import pl.commercelink.products.Product;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PriceFileTest {

    private static final String HEADER = "categoryId;pimId;minGrossPrice;maxGrossPrice;maxGrossSuppliers\n";

    @Test
    void readsTheFiveColumnsOfARow() {
        // when
        List<PriceFileRow> rows = PriceFile.parse(HEADER + "gpu;pim-1;100;150;Acme, Elko\n");

        // then
        assertThat(rows).containsExactly(new PriceFileRow(2, "gpu", "pim-1", "100", "150", "Acme, Elko"));
    }

    @Test
    void readsColumnsByNameWhateverTheirOrderAndCase() {
        // when
        List<PriceFileRow> rows = PriceFile.parse(
                "PimId;CATEGORYID;name;maxGrossSuppliers;maxGrossPrice;minGrossPrice\npim-1;gpu;RTX;Acme;150;100\n");

        // then
        assertThat(rows).containsExactly(new PriceFileRow(2, "gpu", "pim-1", "100", "150", "Acme"));
    }

    @Test
    void theProductNameIsOptionalAndNeverRead() {
        // given
        String header = "categoryId;pimId;productName;minGrossPrice;maxGrossPrice;maxGrossSuppliers\n";
        PriceFileRow row = new PriceFileRow(2, "gpu", "pim-1", "100", "150", "Acme");

        // when / then
        assertThat(PriceFile.parse(header + "gpu;pim-1;Inna nazwa;100;150;Acme\n")).containsExactly(row);
        assertThat(PriceFile.parse(header + "gpu;pim-1;;100;150;Acme\n")).containsExactly(row);
        assertThat(PriceFile.parse(HEADER + "gpu;pim-1;100;150;Acme\n")).containsExactly(row);
    }

    @Test
    void missingTrailingCellsAreEmptyAndBlankRowsAreSkipped() {
        // when
        List<PriceFileRow> rows = PriceFile.parse(HEADER + "gpu;pim-1;100\n\n;;;;\n");

        // then
        assertThat(rows).containsExactly(new PriceFileRow(2, "gpu", "pim-1", "100", "", ""));
    }

    @Test
    void decodesUtf8WithBomAndWindows1250() {
        // when / then
        assertThat(PriceFile.decode("\ufeffŻółw".getBytes(StandardCharsets.UTF_8))).isEqualTo("Żółw");
        assertThat(PriceFile.decode("Żółw".getBytes(Charset.forName("windows-1250")))).isEqualTo("Żółw");
    }

    @Test
    void refusesAFileWithoutARequiredColumn() {
        // when / then
        assertThatThrownBy(() -> PriceFile.parse("categoryId;pimId;minGrossPrice;maxGrossPrice\ngpu;pim-1;1;2\n"))
                .isInstanceOfSatisfying(PriceFileException.class, e -> {
                    assertThat(e.getMessageKey()).isEqualTo("catalog.prices.error.columns");
                    assertThat(e.getArguments()).containsExactly("maxGrossSuppliers");
                });
    }

    @Test
    void refusesAFileWithoutRows() {
        // when / then
        assertThatThrownBy(() -> PriceFile.parse(HEADER))
                .isInstanceOfSatisfying(PriceFileException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("catalog.prices.error.empty"));
        assertThatThrownBy(() -> PriceFile.parse(""))
                .isInstanceOfSatisfying(PriceFileException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("catalog.prices.error.empty"));
    }

    @Test
    void refusesAFileWithAnUnclosedQuoteInsteadOfDroppingRows() {
        // when / then
        assertThatThrownBy(() -> PriceFile.parse(HEADER + "gpu;pim-1;100;150;\"Acme\ngpu;pim-2;1;2;\n"))
                .isInstanceOfSatisfying(PriceFileException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("catalog.prices.error.unreadable"));
    }

    @Test
    void writesCurrentPricesTheWayTheyAreReadBack() {
        // given
        Product priced = product("pim-1", 100, 150, "Acme, Elko");
        priced.setName("Kabel 1,5\"; żółty");
        Product unpriced = product("pim-2", 0, 0, null);

        // when
        byte[] file = PriceFile.write(List.of(priced, unpriced));

        // then
        assertThat(new String(file, StandardCharsets.UTF_8)).startsWith("\ufeff")
                .contains("productName").contains("Kabel 1,5").contains("żółty");
        assertThat(PriceFile.parse(PriceFile.decode(file))).containsExactly(
                new PriceFileRow(2, "gpu", "pim-1", "100", "150", "Acme, Elko"),
                new PriceFileRow(3, "gpu", "pim-2", "0", "0", ""));
    }

    private static Product product(String pimId, int min, int max, String suppliers) {
        Product product = new Product("gpu");
        product.setPimId(pimId);
        product.setSuggestedRetailPrice(min);
        product.setMaxRetailPrice(max);
        product.setMaxRetailPriceSuppliers(suppliers);
        return product;
    }
}
