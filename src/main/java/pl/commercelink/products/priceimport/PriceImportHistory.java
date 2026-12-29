package pl.commercelink.products.priceimport;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import pl.commercelink.starter.storage.FileStorage;
import pl.commercelink.starter.storage.TimeOrderedFileName;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Confirmed price imports of a catalog, one JSON file each in the store's part of the bucket. */
@Slf4j
@Component
public class PriceImportHistory {

    public static final int LISTED_IMPORTS = 10;

    /** Some more than are listed, so an unreadable file does not shorten the list. */
    private static final int LIST_CANDIDATES = 2 * LISTED_IMPORTS;
    private static final String EXTENSION = ".json";

    private final FileStorage fileStorage;
    private final ObjectMapper objectMapper;
    private final String bucketName;
    private final Clock clock;

    public record Entry(String importId, String fileName, long changedCount, long rejectedCount) {

        public String timestamp() {
            return PriceImportHistory.timestampOf(importId);
        }
    }

    @Autowired
    public PriceImportHistory(FileStorage fileStorage, ObjectMapper objectMapper,
                              @Value("${s3.bucket.stores}") String bucketName) {
        this(fileStorage, objectMapper, bucketName, Clock.systemUTC());
    }

    PriceImportHistory(FileStorage fileStorage, ObjectMapper objectMapper, String bucketName, Clock clock) {
        this.fileStorage = fileStorage;
        this.objectMapper = objectMapper;
        this.bucketName = bucketName;
        this.clock = clock;
    }

    public static String timestampOf(String importId) {
        return TimeOrderedFileName.readableTimestampOf(importId).orElse(importId);
    }

    /** The id is exact to a second, so an import of the same second takes the next free one instead of overwriting. */
    String save(String storeId, String catalogId, PriceImportRun run) {
        Instant instant = clock.instant();
        while (fileStorage.canRead(bucketName, key(storeId, catalogId, TimeOrderedFileName.of(instant)))) {
            instant = instant.plusSeconds(1);
        }
        String importId = TimeOrderedFileName.of(instant);
        try {
            fileStorage.put(bucketName, key(storeId, catalogId, importId), objectMapper.writeValueAsBytes(run));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("The price import could not be written", e);
        }
        return importId;
    }

    public List<Entry> newest(String storeId, String catalogId) {
        String prefix = prefix(storeId, catalogId);
        List<String> keys;
        try {
            keys = fileStorage.findKeysByKeyOrder(bucketName, prefix, LIST_CANDIDATES);
        } catch (RuntimeException e) {
            log.error("Price imports under {} could not be listed", prefix, e);
            return List.of();
        }
        return keys.stream()
                .filter(key -> key.endsWith(EXTENSION))
                .flatMap(key -> read(key).map(run -> new Entry(
                        key.substring(prefix.length(), key.length() - EXTENSION.length()),
                        run.fileName(), run.changedCount(), run.rejectedCount())).stream())
                .limit(LISTED_IMPORTS)
                .toList();
    }

    public Optional<PriceImportRun> find(String storeId, String catalogId, String importId) {
        // The id comes from the address: only one of the generated shape may become a part of a key.
        if (TimeOrderedFileName.instantOf(importId).isEmpty()) {
            return Optional.empty();
        }
        String key = key(storeId, catalogId, importId);
        return fileStorage.canRead(bucketName, key) ? read(key) : Optional.empty();
    }

    private Optional<PriceImportRun> read(String key) {
        try {
            return Optional.of(objectMapper.readValue(fileStorage.getBytes(bucketName, key), PriceImportRun.class));
        } catch (IOException | RuntimeException e) {
            log.error("Price import {} could not be read", key, e);
            return Optional.empty();
        }
    }

    private static String key(String storeId, String catalogId, String importId) {
        return prefix(storeId, catalogId) + importId + EXTENSION;
    }

    private static String prefix(String storeId, String catalogId) {
        return storeId + "/product-imports/" + catalogId + "/";
    }
}
