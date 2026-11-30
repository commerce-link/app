package pl.commercelink.inventory.deliveries;

import pl.commercelink.invoicing.api.Invoice;
import pl.commercelink.web.dtos.InvoiceSyncPreview;
import pl.commercelink.web.dtos.InvoiceSyncPreview.MatchState;

/**
 * Whether the sync page would be saved exactly as it opens: every product on its own invoice line at the same price,
 * the delivery's extra costs too, and no invoice line left over. Anything the operator would have to look at or
 * change is not a perfect match (owner's rule, 2026-11-25).
 */
public final class InvoiceAutoMatch {

    private InvoiceAutoMatch() {
    }

    public static boolean isPerfect(InvoiceSyncPreview preview) {
        return !preview.isDeliveryAwaitingApproval()
                && !preview.getMappings().isEmpty()
                && preview.getMappings().stream().allMatch(mapping -> preview.stateOf(mapping) == MatchState.EXACT)
                && matchesOrIsAbsent(preview.getShippingCostState())
                && matchesOrIsAbsent(preview.getPaymentCostState())
                && preview.getUnassignedOptions().isEmpty();
    }

    /**
     * The invoicing system decides for a delivery without a payment: a paid invoice gets it one with the sync
     * (owner's rule, 2026-11-30). A payment the delivery already holds is never changed by the run, so it has to
     * agree with the invoice (paid in full on both sides); a part payment on either side is the operator's to settle.
     */
    public static boolean paymentsAllowSync(Invoice invoice, Delivery delivery) {
        if (delivery.getPayments().isEmpty()) {
            return invoice.paid() || invoice.unpaid();
        }
        return invoice.paid() && delivery.isFullyPaid();
    }

    private static boolean matchesOrIsAbsent(MatchState extraCost) {
        return extraCost == MatchState.EXACT || extraCost == MatchState.NO_COST;
    }
}
