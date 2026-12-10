package pl.commercelink.orders.event;

import org.junit.jupiter.api.Test;
import pl.commercelink.orders.event.AutomatedSupplierAllocationDetails.Line;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AutomatedSupplierAllocationDetailsTest {

    @Test
    void linesComeBackAsTheyWereWritten() {
        // given
        List<Line> lines = List.of(
                new Line("AMD Ryzen 7 9700X", "2", "Acme", "1112.73", "166.27"),
                new Line("Arctic P12 Pro", "1", "AcmeB", "32.58", "6.42"));

        // when
        List<Line> decoded = AutomatedSupplierAllocationDetails.decode(AutomatedSupplierAllocationDetails.encode(lines));

        // then
        assertThat(decoded).isEqualTo(lines);
    }

    @Test
    void separatorInsideANameDoesNotBreakTheLine() {
        // given
        List<Line> lines = List.of(new Line("Kabel\tUSB\nC", "1", "Acme", "10.00", "2.00"));

        // when
        List<Line> decoded = AutomatedSupplierAllocationDetails.decode(AutomatedSupplierAllocationDetails.encode(lines));

        // then
        assertThat(decoded).containsExactly(new Line("Kabel USB C", "1", "Acme", "10.00", "2.00"));
    }

    @Test
    void detailsThatAreNotLinesGiveNone() {
        // when / then
        assertThat(AutomatedSupplierAllocationDetails.decode("AMD Ryzen × 1 → Acme")).isEmpty();
        assertThat(AutomatedSupplierAllocationDetails.decode(null)).isEmpty();
    }
}
