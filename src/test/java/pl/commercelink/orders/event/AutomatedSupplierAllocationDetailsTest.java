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
                Line.of("AMD Ryzen 7 9700X", 2, "Acme", 1112.73, 166.27),
                Line.of("Arctic P12 Pro", 1, "AcmeB", 32.58, 6.42));

        // when
        List<Line> decoded = AutomatedSupplierAllocationDetails.decode(AutomatedSupplierAllocationDetails.encode(lines));

        // then
        assertThat(decoded).isEqualTo(lines);
    }

    @Test
    void separatorInsideANameDoesNotBreakTheLine() {
        // given
        List<Line> lines = List.of(Line.of("Kabel\tUSB\nC", 1, "Acme", 10, 2));

        // when
        List<Line> decoded = AutomatedSupplierAllocationDetails.decode(AutomatedSupplierAllocationDetails.encode(lines));

        // then
        assertThat(decoded).containsExactly(Line.of("Kabel USB C", 1, "Acme", 10, 2));
    }

    @Test
    void amountsAreKeptToTheGrosz() {
        // given
        List<Line> lines = List.of(Line.of("Arctic P12 Pro", 1, "Acme", 721.235, 6.4));

        // when
        String encoded = AutomatedSupplierAllocationDetails.encode(lines);

        // then
        assertThat(encoded).isEqualTo("Arctic P12 Pro\t1\tAcme\t721.24\t6.40");
    }

    @Test
    void lineWithAnAmountThatIsNoNumberIsSkipped() {
        // when / then
        assertThat(AutomatedSupplierAllocationDetails.decode("Arctic P12 Pro\t1\tAcme\t721,24 PLN\t6.40")).isEmpty();
    }

    @Test
    void detailsThatAreNotLinesGiveNone() {
        // when / then
        assertThat(AutomatedSupplierAllocationDetails.decode("AMD Ryzen × 1 → Acme")).isEmpty();
        assertThat(AutomatedSupplierAllocationDetails.decode(null)).isEmpty();
    }
}
