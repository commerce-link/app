package pl.commercelink.products.priceimport;

import java.util.List;

/**
 * One import: the uploaded file's name and what became of its rows. The unchanged ones are only counted: a file of a
 * whole catalog has thousands of them. Stored as JSON by {@link PriceImportHistory}.
 */
public record PriceImportRun(String fileName, List<PriceImportLine> lines, long unchangedCount) {

    public static PriceImportRun of(String fileName, List<PriceImportLine> lines) {
        List<PriceImportLine> shown = lines.stream()
                .filter(line -> line.status() != PriceImportLine.Status.UNCHANGED)
                .toList();
        return new PriceImportRun(fileName, shown, lines.size() - shown.size());
    }

    public long changedCount() {
        return count(PriceImportLine.Status.CHANGED);
    }

    public long rejectedCount() {
        return count(PriceImportLine.Status.REJECTED);
    }

    public long count(PriceImportLine.Status status) {
        return lines.stream().filter(line -> line.status() == status).count();
    }
}
