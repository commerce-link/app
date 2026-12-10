package pl.commercelink.orders.fulfilment;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import pl.commercelink.inventory.supplier.SupplierRegistry;

import java.util.List;

/**
 * "Zasugeruj dostawców": picks, among the offers of the given groups, the suppliers to order from, and marks the
 * cheapest variant's groups as accepted. One algorithm for the fulfilment queue, where the operator confirms the
 * suggestion, and for {@link AutomatedSupplierFulfilment}, where nobody does.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
class FulfilmentSuggestion {

    private final SupplierRegistry supplierRegistry;

    /** The exact finder: the cheapest whole, goods plus the suppliers' shipping, for every number of suppliers. */
    List<FulfilmentVariant> exact(List<FulfilmentGroup> entries) {
        return suggest(new SupplierSubsetPathFinder(supplierRegistry).resolve(entries), entries);
    }

    List<FulfilmentVariant> heuristic(List<FulfilmentGroup> entries) {
        return suggest(new FulfilmentPathFinder(supplierRegistry).resolve(entries), entries);
    }

    private static List<FulfilmentVariant> suggest(List<FulfilmentPath> paths, List<FulfilmentGroup> entries) {
        List<FulfilmentVariant> variants = FulfilmentVariant.listFrom(paths);
        variants.stream().filter(FulfilmentVariant::isCheapest).findFirst().ifPresent(variant -> variant.applyTo(entries));
        return variants;
    }
}
