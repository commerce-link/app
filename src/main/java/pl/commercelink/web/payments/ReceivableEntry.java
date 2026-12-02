package pl.commercelink.web.payments;

import pl.commercelink.orders.*;
import pl.commercelink.payments.api.PaymentSource;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * An open order whose customer still owes money or is owed a refund (spec §5.2), or an order cancelled with the
 * customer's money still on it. Urgency follows fulfilment (spec D3):
 * goods that left without the money are urgent; cash on delivery is normal until the order is Delivered.
 */
public record ReceivableEntry(Order order, double unpaid, PaymentsAmounts.Standing standing, PaymentSource method,
                              Urgency urgency, LocalDate shipDate, boolean shipped, boolean delivered) {

    public static final Set<OrderStatus> OPEN_STATUSES = EnumSet.of(OrderStatus.New, OrderStatus.Blocked,
            OrderStatus.Assembly, OrderStatus.Assembled, OrderStatus.Realization, OrderStatus.Shipping, OrderStatus.Delivered);

    public enum Urgency {
        SHIPPED_UNPAID, COD_UNSETTLED, SHIP_OVERDUE, SHIP_TODAY, SHIP_TOMORROW, SHIP_IN_TWO_DAYS, NONE;

        public boolean isBad() {
            return this == SHIPPED_UNPAID || this == COD_UNSETTLED;
        }

        public boolean isWarn() {
            return this == SHIP_OVERDUE || this == SHIP_TODAY || this == SHIP_TOMORROW || this == SHIP_IN_TWO_DAYS;
        }
    }

    public static Optional<ReceivableEntry> of(Order order, LocalDate today) {
        double unpaid = order.getUnpaidAmount();
        if (PaymentsAmounts.isZero(unpaid)) {
            return Optional.empty();
        }
        PaymentSource method = method(order);
        boolean cod = method == PaymentSource.CashOnDelivery;
        boolean shipped = !OrderAttention.isBeforeShipping(order) || order.hasShippedShipment();
        boolean delivered = order.getStatus() == OrderStatus.Delivered;
        double paid = order.getPaidAmount();
        PaymentsAmounts.Standing standing = unpaid < 0 ? PaymentsAmounts.Standing.REFUND
                : paid > PaymentsAmounts.EPSILON ? PaymentsAmounts.Standing.UNDERPAID
                : cod ? PaymentsAmounts.Standing.COD : PaymentsAmounts.Standing.UNPAID;
        LocalDate shipDate = !shipped ? order.getShippingDueAt()
                : latest(order, delivered ? Shipment::getDeliveredAt : Shipment::getShippedAt);
        // nothing of a cancelled order is waiting to ship or was shipped unpaid: only its balance is left to settle
        Urgency urgency = unpaid < 0 || order.hasStatus(OrderStatus.Cancelled) ? Urgency.NONE : urgency(cod, shipped, delivered, order.getShippingDueAt(), today);
        return Optional.of(new ReceivableEntry(order, unpaid, standing, method, urgency, shipDate, shipped, delivered));
    }

    public boolean owes() {
        return unpaid > 0;
    }

    /** Every method the order waits for: those of its pending payments, else {@link #method}. */
    public Set<PaymentSource> methods() {
        Set<PaymentSource> waited = order.getPendingPayments().stream()
                .map(Payment::getSource)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return waited.isEmpty() && method != null ? Set.of(method) : waited;
    }

    public double amount() {
        return Math.abs(unpaid);
    }

    private static Urgency urgency(boolean cod, boolean shipped, boolean delivered, LocalDate due, LocalDate today) {
        if (cod) {
            return delivered ? Urgency.COD_UNSETTLED : Urgency.NONE;
        }
        if (shipped) {
            return Urgency.SHIPPED_UNPAID;
        }
        if (due == null) {
            return Urgency.NONE;
        }
        long days = ChronoUnit.DAYS.between(today, due);
        return days < 0 ? Urgency.SHIP_OVERDUE : days == 0 ? Urgency.SHIP_TODAY : days == 1 ? Urgency.SHIP_TOMORROW
                : days == 2 ? Urgency.SHIP_IN_TWO_DAYS : Urgency.NONE;
    }

    /**
     * The method the customer chose: the pending payment's source, else the latest payment's (spec §5.2).
     */
    private static PaymentSource method(Order order) {
        Payment pending = order.getPendingPayment();
        if (pending != null && pending.getSource() != null) {
            return pending.getSource();
        }
        Payment latest = order.getLatestPayment();
        return latest == null ? null : latest.getSource();
    }

    /** "doręczone dd.MM" must not show the shipping date of a parcel whose delivery was never recorded. */
    private static LocalDate latest(Order order, Function<Shipment, LocalDateTime> date) {
        return order.getShipments().stream()
                .map(date)
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .map(LocalDateTime::toLocalDate)
                .orElse(null);
    }
}
