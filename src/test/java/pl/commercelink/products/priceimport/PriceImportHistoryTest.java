package pl.commercelink.products.priceimport;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pl.commercelink.starter.storage.FileStorage;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PriceImportHistoryTest {

    private static final String BUCKET = "stores";
    private static final String PREFIX = "store-1/product-imports/catalog-1/";
    private static final Instant NOW = Instant.parse("2026-08-13T01:31:05Z");
    private static final String IMPORT_ID = "8213415334_2026-08-13_01-31-05";
    private static final PriceImportRun RUN = new PriceImportRun("ceny.csv", List.of(
            new PriceImportLine(new PriceFileRow(2, "gpu", "pim-1", "120", "", ""), "product-1", "RTX",
                    new PriceValues(100, 150, "Acme"), new PriceValues(120, 150, "Acme"), null),
            new PriceImportLine(new PriceFileRow(3, "gpu", "pim-2", "abc", "", ""), "product-2", "GTX",
                    new PriceValues(10, 0, ""), null, PriceImportRejection.INVALID_PRICE)), 7);

    @Mock
    private FileStorage fileStorage;

    private PriceImportHistory history;

    @BeforeEach
    void setUp() {
        history = new PriceImportHistory(fileStorage, new ObjectMapper(), BUCKET, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void anImportIsReadBackAsItWasSaved() {
        // given
        ArgumentCaptor<byte[]> stored = ArgumentCaptor.forClass(byte[].class);

        // when
        String importId = history.save("store-1", "catalog-1", RUN);

        // then
        assertThat(importId).isEqualTo(IMPORT_ID);
        verify(fileStorage).put(eq(BUCKET), eq(PREFIX + IMPORT_ID + ".json"), stored.capture());
        when(fileStorage.canRead(BUCKET, PREFIX + IMPORT_ID + ".json")).thenReturn(true);
        when(fileStorage.getBytes(BUCKET, PREFIX + IMPORT_ID + ".json")).thenReturn(stored.getValue());
        assertThat(history.find("store-1", "catalog-1", IMPORT_ID)).contains(RUN);
    }

    @Test
    void twoImportsOfOneSecondKeepTheirOwnFiles() {
        // given
        when(fileStorage.canRead(eq(BUCKET), any())).thenReturn(true, false);

        // when
        String importId = history.save("store-1", "catalog-1", RUN);

        // then
        assertThat(importId).endsWith("2026-08-13_01-31-06");
    }

    @Test
    void anIdOfAnotherShapeIsNeverLookedUp() {
        // when / then
        assertThat(history.find("store-1", "catalog-1", "../../store-2/product-imports/x")).isEmpty();
        verify(fileStorage, never()).canRead(any(), any());
    }

    @Test
    void listsTheTenNewestReadableImports() throws Exception {
        // given
        byte[] readable = new ObjectMapper().writeValueAsBytes(RUN);
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            keys.add(PREFIX + "82134153%02d_2026-08-13_01-31-%02d.json".formatted(i, 59 - i));
        }
        when(fileStorage.findKeysByKeyOrder(eq(BUCKET), eq(PREFIX), anyInt())).thenReturn(keys);
        when(fileStorage.getBytes(eq(BUCKET), any())).thenReturn("{".getBytes(StandardCharsets.UTF_8), readable);

        // when
        List<PriceImportHistory.Entry> entries = history.newest("store-1", "catalog-1");

        // then
        assertThat(entries).hasSize(10);
        assertThat(entries.get(0).importId()).isEqualTo("8213415301_2026-08-13_01-31-58");
        assertThat(entries.get(0).fileName()).isEqualTo("ceny.csv");
        assertThat(entries.get(0).changedCount()).isEqualTo(1);
        assertThat(entries.get(0).rejectedCount()).isEqualTo(1);
    }
}
