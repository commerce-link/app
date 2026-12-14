package pl.commercelink.web.orders;

import org.junit.jupiter.api.Test;
import pl.commercelink.orders.event.AutomatedSupplierAllocationDetails;

import static org.assertj.core.api.Assertions.assertThat;

class AllocationRowTest {

    @Test
    void amountsAreFormattedLikeTheOtherAmountsOfTheOrderPage() {
        // given
        AutomatedSupplierAllocationDetails.Line line =
                AutomatedSupplierAllocationDetails.Line.of("Ryzen 9", 2, "Acme", 1833.5, 166.27);

        // when
        OrderPageModel.AllocationRow row = OrderPageModel.AllocationRow.of(line);

        // then
        assertThat(row.price()).isEqualTo(Money.format(1833.5));
        assertThat(row.profit()).isEqualTo(Money.format(166.27));
        assertThat(row.qty()).isEqualTo(2);
    }
}
