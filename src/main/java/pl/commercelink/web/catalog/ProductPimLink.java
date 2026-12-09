package pl.commercelink.web.catalog;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import pl.commercelink.inventory.InventoryKey;
import pl.commercelink.pim.api.PimEntry;
import pl.commercelink.products.Product;
import pl.commercelink.products.ProductRepository;
import pl.commercelink.products.brand.BrandMapper;
import pl.commercelink.products.information.StorePimAliases;
import pl.commercelink.taxonomy.UnifiedProductIdentifiers;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Links a product to the PIM entry whose id the merchant typed, or unlinks it. PIM never moves a product when an
 * entry's codes are edited, so this is the only way a link changes after the product was created; typing the id the
 * product already has takes the entry's current codes. A linked product carries the entry's EAN, manufacturer code
 * and brand: offers are matched by pim id or by EAN, and a product left with the codes of another entry would
 * collect the offers of both.
 */
@Component
@RequiredArgsConstructor
public class ProductPimLink {

    public static final String BLANK = "product.pim.link.error.blank";
    public static final String UNKNOWN = "product.pim.link.error.unknown";
    public static final String TAKEN = "product.pim.link.error.taken";
    public static final String DUPLICATE = "product.error.duplicate";

    private final StorePimAliases aliases;
    private final ProductRepository productRepository;
    private final BrandMapper brandMapper;

    /**
     * Links and saves the product, or refuses and saves nothing. A global id the store has cloned leads to the clone,
     * the entry the store uses in its place. An entry of another store is answered like one that does not exist.
     */
    public Outcome link(String storeId, Product product, String typedPimId) {
        String pimId = StringUtils.trimToNull(typedPimId);
        if (pimId == null) {
            return Outcome.refused(BLANK);
        }
        Optional<PimEntry> found = aliases.effectiveEntry(storeId, pimId)
                .filter(entry -> entry.global() || storeId.equals(entry.ownerStoreId()));
        if (found.isEmpty()) {
            return Outcome.refused(UNKNOWN);
        }
        PimEntry entry = found.get();
        List<Product> others = productRepository.findAll(product.getCategoryId()).stream()
                .filter(other -> !other.getProductId().equals(product.getProductId()))
                .toList();
        // The category keeps one product per entry, as a save of the product form does: the price list would price
        // the entry twice.
        Set<String> entryIds = aliases.aliasesOf(storeId, entry.pimId());
        if (others.stream().anyMatch(other -> other.getPimId() != null && entryIds.contains(other.getPimId()))) {
            return Outcome.refused(TAKEN);
        }
        String ean = ownOrEntrys(product.getEan(), entry.primaryGtin(), entry.gtins(),
                UnifiedProductIdentifiers::unifyEan);
        String manufacturerCode = ownOrEntrys(product.getManufacturerCode(), entry.primaryMpn(), entry.mpns(),
                UnifiedProductIdentifiers::unifyMfn);
        // compared by EAN alone: the pim ids were compared above, through the aliases
        InventoryKey key = InventoryKey.fromEan(ean);
        if (ean != null && others.stream().anyMatch(other -> key.matches(InventoryKey.fromEan(other.getEan())))) {
            return Outcome.refused(DUPLICATE);
        }
        List<String> before = held(product);
        product.setPimId(entry.pimId());
        product.setEan(ean);
        product.setManufacturerCode(manufacturerCode);
        if (StringUtils.isNotBlank(entry.brand())) {
            product.setBrand(brandMapper.unifyBrand(entry.brand()));
        }
        productRepository.save(product);
        // Nothing new to take is told apart: this instance's index copy follows PIM by minutes, so right after an
        // edit there the same id may still give the old codes, and "linked" would read as "refreshed".
        return new Outcome(entry, null, !before.equals(held(product)));
    }

    /** The entry the store uses for the product's pim id; empty when this instance's index copy does not know it. */
    public Optional<PimEntry> entryOf(String storeId, String pimId) {
        return aliases.effectiveEntry(storeId, pimId);
    }

    /** Clears the link and saves; the codes and the brand stay, and become editable on the product page. */
    public void detach(Product product) {
        product.setPimId(null);
        productRepository.save(product);
    }

    // The product's own code when the entry holds it (compared unified: codes saved before unification differ only
    // in form), else the entry's primary, else its first; an entry without such codes leaves the product's.
    private static String ownOrEntrys(String own, Optional<String> primary, List<String> all,
                                      UnaryOperator<String> unify) {
        List<String> ofEntry = all.stream().filter(StringUtils::isNotBlank).toList();
        if (ofEntry.isEmpty()) {
            return own;
        }
        if (own != null && ofEntry.stream().map(unify).anyMatch(unify.apply(own)::equals)) {
            return own;
        }
        return primary.filter(StringUtils::isNotBlank).orElse(ofEntry.get(0));
    }

    private static List<String> held(Product product) {
        return Arrays.asList(product.getPimId(), product.getEan(), product.getManufacturerCode(), product.getBrand());
    }

    /**
     * The entry the product was linked to, or the message key of why nothing was saved.
     *
     * @param changed false when the product already had this entry with the codes and brand the index copy holds
     */
    public record Outcome(PimEntry entry, String error, boolean changed) {

        /** A link that took something new, or a refusal. */
        public Outcome(PimEntry entry, String error) {
            this(entry, error, entry != null);
        }

        static Outcome refused(String error) {
            return new Outcome(null, error);
        }

        public boolean linked() {
            return error == null;
        }
    }
}
