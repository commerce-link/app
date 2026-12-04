package pl.commercelink.orders;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

import static org.assertj.core.api.Assertions.assertThat;

class ShipmentPickupTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 6, 10, 0);

    @Test
    void pendingKeepsTheChosenWindowAndOrderedKeepsItWithThePickupId() {
        // given
        ShipmentPickup pending = ShipmentPickup.pending("cmd-1", NOW, LocalDate.of(2026, 10, 7),
                LocalTime.of(9, 0), LocalTime.of(17, 0));

        // when
        ShipmentPickup ordered = pending.ordered("20261006800071");

        // then
        assertThat(pending.isPendingFor("cmd-1")).isTrue();
        assertThat(ordered.isOrdered()).isTrue();
        assertThat(ordered.getPickupId()).isEqualTo("20261006800071");
        assertThat(ordered.getWindow().getDate()).isEqualTo("2026-10-07");
        assertThat(ordered.getWindow().getFrom()).isEqualTo("09:00");
        assertThat(ordered.getWindow().getTo()).isEqualTo("17:00");
        assertThat(pending.getPickupId()).isNull();
    }

    @Test
    void aPickupOrderedWithoutAWindowIsStoredAsOneTheCarrierBooked() {
        // given
        ShipmentPickup pending = ShipmentPickup.pendingWithoutWindow("cmd-1", NOW);

        // when
        ShipmentPickup ordered = pending.ordered("1014314455");

        // then: the shape an app version from before this state already shows, with the number and no window
        assertThat(pending.isPendingFor("cmd-1")).isTrue();
        assertThat(pending.getWindow()).isNull();
        assertThat(ordered.isOrdered()).isTrue();
        assertThat(ordered.isBookedByCarrier()).isTrue();
        assertThat(ordered.getPickupId()).isEqualTo("1014314455");
        assertThat(ordered.getWindow()).isNull();
        assertThat(ordered.getCommand()).isNull();
    }

    @Test
    void anOrderedPickupWithACommandButNoWindowIsShownAsOneTheCarrierBooked() {
        // given: what an app version from before pickups without a window stores when it settles one
        ShipmentPickup settledByOlderVersion = ShipmentPickup.pendingWithoutWindow("cmd-1", NOW);
        settledByOlderVersion.setStatus(ShipmentPickupStatus.ORDERED);
        settledByOlderVersion.setPickupId("1014314455");

        // when / then
        assertThat(settledByOlderVersion.getCommand()).isNotNull();
        assertThat(settledByOlderVersion.isBookedByCarrier()).isTrue();
    }

    @Test
    void aPickupOrderedWithoutAWindowKeepsTheOneTheCarrierSet() {
        // given
        ShipmentPickupWindow booked = ShipmentPickupWindow.of(LocalDate.of(2026, 12, 4), LocalTime.of(9, 0),
                LocalTime.of(15, 0));

        // when
        ShipmentPickup ordered = ShipmentPickup.pendingWithoutWindow("cmd-1", NOW).ordered("1014314455", booked);

        // then
        assertThat(ordered.isOrdered()).isTrue();
        assertThat(ordered.isBookedByCarrier()).isFalse();
        assertThat(ordered.getWindow().getDate()).isEqualTo("2026-12-04");
        assertThat(ordered.getWindow().getFrom()).isEqualTo("09:00");
    }

    @Test
    void theWindowChosenWhenOrderingIsNotReplacedByTheCarriers() {
        // given
        ShipmentPickup pending = ShipmentPickup.pending("cmd-1", NOW, LocalDate.of(2026, 10, 7),
                LocalTime.of(9, 0), LocalTime.of(17, 0));

        // when
        ShipmentPickup ordered = pending.ordered("P-1",
                ShipmentPickupWindow.of(LocalDate.of(2026, 10, 8), LocalTime.of(10, 0), LocalTime.of(12, 0)));

        // then
        assertThat(ordered.getWindow().getDate()).isEqualTo("2026-10-07");
    }

    @Test
    void aPickupOrderedWithAWindowIsNotOneTheCarrierBooked() {
        // when
        ShipmentPickup ordered = ShipmentPickup.pending("cmd-1", NOW, LocalDate.of(2026, 10, 7),
                LocalTime.of(9, 0), LocalTime.of(17, 0)).ordered("P-1");

        // then
        assertThat(ordered.isBookedByCarrier()).isFalse();
    }

    @Test
    void aFailedPickupCanBeOrderedAgain() {
        // when
        ShipmentPickup failed = ShipmentPickup.pending("cmd-1", NOW, LocalDate.of(2026, 10, 7),
                LocalTime.of(9, 0), LocalTime.of(17, 0)).failed("Termin niedostępny");

        // then
        assertThat(failed.isAwaiting()).isTrue();
        assertThat(failed.isFailed()).isTrue();
        assertThat(failed.getCommand().getError()).isEqualTo("Termin niedostępny");
        assertThat(failed.isPendingFor("cmd-1")).isFalse();
    }

    @Test
    void notRequiredIsNeitherAwaitingNorPending() {
        // when
        ShipmentPickup pickup = ShipmentPickup.notRequired();

        // then
        assertThat(pickup.isAwaiting()).isFalse();
        assertThat(pickup.isPending()).isFalse();
    }

    @Test
    void aPickupPendingPastTheTimeoutCanBeOrderedAgainWhileItsCommandStillMatches() {
        // given
        LocalDateTime now = LocalDateTime.now();
        ShipmentPickup fresh = ShipmentPickup.pending("cmd-1", now.minusMinutes(9), LocalDate.of(2026, 10, 7),
                LocalTime.of(9, 0), LocalTime.of(17, 0));
        ShipmentPickup stuck = ShipmentPickup.pending("cmd-1", now.minusMinutes(11), LocalDate.of(2026, 10, 7),
                LocalTime.of(9, 0), LocalTime.of(17, 0));

        // then
        assertThat(fresh.isAwaiting()).isFalse();
        assertThat(fresh.isInProgress(now)).isTrue();
        assertThat(stuck.isAwaiting()).isTrue();
        assertThat(stuck.isInProgress(now)).isFalse();
        assertThat(stuck.isUnconfirmed(now)).isTrue();
        assertThat(stuck.isPendingFor("cmd-1")).isTrue();
    }

    @Test
    void aPickupTheCarrierBookedIsOrderedWithoutAWindowAndCannotBeOrderedAgain() {
        // when
        ShipmentPickup booked = ShipmentPickup.bookedByCarrier("APP/CRIN/13023761");

        // then
        assertThat(booked.isOrdered()).isTrue();
        assertThat(booked.isBookedByCarrier()).isTrue();
        assertThat(booked.isAwaiting()).isFalse();
        assertThat(booked.getPickupId()).isEqualTo("APP/CRIN/13023761");
        assertThat(booked.getWindow()).isNull();
        assertThat(booked.getCommand()).isNull();
    }

    @Test
    void aPickupWeOrderedIsNotTakenForOneTheCarrierBooked() {
        // when
        ShipmentPickup ordered = ShipmentPickup.pending("cmd-1", NOW, LocalDate.of(2026, 10, 7),
                LocalTime.of(9, 0), LocalTime.of(17, 0)).ordered("20261006800071");

        // then
        assertThat(ordered.isBookedByCarrier()).isFalse();
    }
}
