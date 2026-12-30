package pl.commercelink.products.priceimport;

import com.opencsv.CSVReader;
import com.opencsv.CSVReaderBuilder;
import com.opencsv.RFC4180ParserBuilder;
import com.opencsv.exceptions.CsvValidationException;
import org.apache.commons.lang3.StringUtils;
import pl.commercelink.products.Product;
import pl.commercelink.starter.csv.CSVLoader;
import pl.commercelink.starter.csv.CSVReady;
import pl.commercelink.starter.csv.CSVWriter;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The CSV of a price import: what is downloaded with the current prices and uploaded with the new ones. */
public final class PriceFile {

    public static final int MAX_BYTES = 1024 * 1024;

    private static final String CATEGORY_ID = "categoryId";
    private static final String PIM_ID = "pimId";
    /** Only for the person working on the file: it is written, and neither required nor read back. */
    private static final String PRODUCT_NAME = "productName";
    private static final String MIN_GROSS_PRICE = "minGrossPrice";
    private static final String MAX_GROSS_PRICE = "maxGrossPrice";
    private static final String MAX_GROSS_SUPPLIERS = "maxGrossSuppliers";
    private static final String[] HEADERS =
            {CATEGORY_ID, PIM_ID, PRODUCT_NAME, MIN_GROSS_PRICE, MAX_GROSS_PRICE, MAX_GROSS_SUPPLIERS};
    private static final String[] REQUIRED_HEADERS =
            {CATEGORY_ID, PIM_ID, MIN_GROSS_PRICE, MAX_GROSS_PRICE, MAX_GROSS_SUPPLIERS};

    private static final String BOM = "\ufeff";
    private static final Charset POLISH_EXCEL = Charset.forName("windows-1250");

    private PriceFile() {
    }

    /** Excel reads a CSV as UTF-8 only when it starts with a byte order mark. */
    static byte[] write(List<Product> products) {
        try {
            byte[] mark = BOM.getBytes(StandardCharsets.UTF_8);
            byte[] rows = new CSVWriter().writeAllRowsToBytes(products.stream().map(PriceFile::row).toList(), HEADERS);
            return ByteBuffer.allocate(mark.length + rows.length).put(mark).put(rows).array();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String decode(byte[] content) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
        } catch (CharacterCodingException e) {
            text = new String(content, POLISH_EXCEL);
        }
        return StringUtils.removeStart(text, BOM);
    }

    /**
     * Reads the file with its own reader: CSVLoader skips a malformed row, and here an unclosed quote would silently
     * take the prices of the rows after it.
     */
    public static List<PriceFileRow> parse(String content) {
        List<PriceFileRow> rows = new ArrayList<>();
        try (CSVReader reader = new CSVReaderBuilder(new StringReader(content))
                .withCSVParser(new RFC4180ParserBuilder().withSeparator(CSVLoader.DEFAULT_SEPARATOR).build())
                .build()) {
            String[] header = reader.readNext();
            if (header == null || isBlank(header)) {
                throw new PriceFileException("catalog.prices.error.empty");
            }
            int[] columns = Arrays.stream(REQUIRED_HEADERS).mapToInt(name -> indexOf(header, name)).toArray();
            String[] cells;
            while ((cells = reader.readNext()) != null) {
                if (!isBlank(cells)) {
                    rows.add(new PriceFileRow((int) reader.getLinesRead(), cell(cells, columns[0]), cell(cells, columns[1]),
                            cell(cells, columns[2]), cell(cells, columns[3]), cell(cells, columns[4])));
                }
            }
        } catch (IOException | CsvValidationException e) {
            throw new PriceFileException("catalog.prices.error.unreadable");
        }
        if (rows.isEmpty()) {
            throw new PriceFileException("catalog.prices.error.empty");
        }
        return rows;
    }

    private static CSVReady row(Product product) {
        PriceValues values = PriceValues.of(product);
        return () -> new String[]{product.getCategoryId(), product.getPimId(),
                StringUtils.defaultString(product.getName()), String.valueOf(values.minGrossPrice()),
                String.valueOf(values.maxGrossPrice()), values.maxGrossSuppliers()};
    }

    private static int indexOf(String[] header, String name) {
        for (int i = 0; i < header.length; i++) {
            if (name.equalsIgnoreCase(StringUtils.trim(header[i]))) {
                return i;
            }
        }
        throw new PriceFileException("catalog.prices.error.columns", name);
    }

    private static boolean isBlank(String[] cells) {
        return Arrays.stream(cells).allMatch(StringUtils::isBlank);
    }

    private static String cell(String[] cells, int index) {
        return index < cells.length ? StringUtils.trimToEmpty(cells[index]) : "";
    }
}
