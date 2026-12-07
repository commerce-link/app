package pl.commercelink.financials;

import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pl.commercelink.inventory.deliveries.DeliveriesRepository;
import pl.commercelink.inventory.deliveries.Delivery;
import pl.commercelink.orders.*;
import pl.commercelink.payments.api.PaymentSource;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FinancialReportGeneratorTest {

    private static final String STORE = "s1";
    private static final LocalDate FROM = LocalDate.of(2026, 9, 1);
    private static final LocalDate TO = LocalDate.of(2026, 9, 3);

    @Mock
    private OrdersRepository ordersRepository;
    @Mock
    private OrderItemsRepository orderItemsRepository;
    @Mock
    private DeliveriesRepository deliveriesRepository;
    @InjectMocks
    private FinancialReportGenerator generator;

    private final List<Order> orders = new ArrayList<>();
    private final Map<String, List<OrderItem>> items = new LinkedHashMap<>();

    @BeforeEach
    void stubBatchReads() {
        lenient().when(ordersRepository.findByIds(eq(STORE), anyList())).thenAnswer(call -> {
            List<String> ids = call.getArgument(1);
            return orders.stream().filter(o -> ids.contains(o.getOrderId())).toList();
        });
        lenient().when(orderItemsRepository.findByOrderIds(anyList())).thenAnswer(call -> {
            List<String> ids = call.getArgument(0);
            Map<String, List<OrderItem>> chunk = new LinkedHashMap<>();
            ids.forEach(id -> chunk.put(id, items.getOrDefault(id, List.of())));
            return chunk;
        });
    }

    @Test
    void splitsSalesByDayAndChannelWithAnEntryForEveryDayOfTheRange() {
        // given
        order("o1", LocalDateTime.of(2026, 9, 1, 10, 0), false, 123, 80);
        order("o2", LocalDateTime.of(2026, 9, 1, 12, 0), true, 246, 160);
        order("o3", LocalDateTime.of(2026, 9, 3, 9, 0), false, 123, 80);
        when(ordersRepository.findAllPastOrders(FROM, TO, STORE)).thenReturn(List.of(
                index("o1"), index("o2"), index("o3")));
        when(deliveriesRepository.findAll(eq(STORE), any(), any())).thenReturn(List.of());

        // when
        FinancialReports reports = generator.generate(STORE, FROM, TO);

        // then
        assertThat(reports.days()).extracting(DailySales::day)
                .containsExactly(FROM, FROM.plusDays(1), TO);
        DailySales first = reports.days().get(0);
        assertThat(first.ownOrders()).isEqualTo(1);
        assertThat(first.ownPriceNet()).isCloseTo(100, within(0.01));
        assertThat(first.ownProfitNet()).isCloseTo(20, within(0.01));
        assertThat(first.marketplaceOrders()).isEqualTo(1);
        assertThat(first.marketplacePriceNet()).isCloseTo(200, within(0.01));
        assertThat(reports.days().get(1).ownOrders() + reports.days().get(1).marketplaceOrders()).isZero();
        assertThat(reports.days().stream().mapToDouble(DailySales::ownPriceNet).sum())
                .isCloseTo(reports.ownSources().getTotalPrice(), within(0.01));
    }

    @Test
    void groupsDeliveriesBySupplierAndKeepsTheOnesWithoutASupplierLast() {
        // given
        when(ordersRepository.findAllPastOrders(FROM, TO, STORE)).thenReturn(List.of());
        when(deliveriesRepository.findAll(eq(STORE), any(), any())).thenReturn(List.of(
                delivery("AB", 10, 1), delivery("Action", 15, 0), delivery("Action", 5, 2.5), delivery(null, 7, 0)));

        // when
        FinancialReports reports = generator.generate(STORE, FROM, TO);

        // then
        assertThat(reports.suppliers()).containsExactly(
                new SupplierDeliveries("Action", 2, 20, 2.5),
                new SupplierDeliveries("AB", 1, 10, 1),
                new SupplierDeliveries(null, 1, 7, 0));
        assertThat(reports.suppliers().stream().mapToDouble(SupplierDeliveries::shippingCost).sum())
                .isEqualTo(reports.ownSources().getTotalShippingCost());
    }

    @Test
    void readsOrdersAndItemsInBatchesNeverOneByOne() {
        // given
        order("o1", LocalDateTime.of(2026, 9, 1, 10, 0), false, 123, 80);
        when(ordersRepository.findAllPastOrders(FROM, TO, STORE)).thenReturn(List.of(index("o1")));
        when(deliveriesRepository.findAll(eq(STORE), any(), any())).thenReturn(List.of());

        // when
        FinancialReports reports = generator.generate(STORE, FROM, TO);

        // then
        assertThat(reports.ownSources().getTotalNumberOfOrders()).isEqualTo(1);
        verify(ordersRepository, never()).findById(any(), any());
        verify(orderItemsRepository, never()).findByOrderId(any());
    }

    @Test
    void countsEveryOrderWhenTheItemsAreReadInSeveralChunks() {
        // given
        List<OrderIndexEntry> index = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            order("o" + i, LocalDateTime.of(2026, 9, 1, 10, 0), false, 123 * (i + 1), 80);
            index.add(index("o" + i));
        }
        when(ordersRepository.findAllPastOrders(FROM, TO, STORE)).thenReturn(index);
        when(deliveriesRepository.findAll(eq(STORE), any(), any())).thenReturn(List.of());

        // when
        FinancialReports reports = generator.generate(STORE, FROM, TO);

        // then
        assertThat(reports.ownSources().getTotalNumberOfOrders()).isEqualTo(60);
        assertThat(reports.ownSources().getTotalPrice()).isCloseTo(100.0 * 60 * 61 / 2, within(0.01));
        assertThat(reports.days().get(0).ownOrders()).isEqualTo(60);
        verify(orderItemsRepository, times(3)).findByOrderIds(anyList());
    }

    @Test
    void neverHasMoreThanFourItemChunksInFlightForOneReport() throws Exception {
        // given
        List<OrderIndexEntry> index = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            order("o" + i, LocalDateTime.of(2026, 9, 1, 10, 0), false, 123, 80);
            index.add(index("o" + i));
        }
        when(ordersRepository.findAllPastOrders(FROM, TO, STORE)).thenReturn(index);
        when(deliveriesRepository.findAll(eq(STORE), any(), any())).thenReturn(List.of());
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger maxInFlight = new AtomicInteger();
        CountDownLatch fourInFlight = new CountDownLatch(4);
        when(orderItemsRepository.findByOrderIds(anyList())).thenAnswer(call -> {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            fourInFlight.countDown();
            // holds the first calls until four overlap, so an uncapped pool of eight would show up as more
            fourInFlight.await(5, TimeUnit.SECONDS);
            List<String> ids = call.getArgument(0);
            Map<String, List<OrderItem>> chunk = new LinkedHashMap<>();
            ids.forEach(id -> chunk.put(id, items.get(id)));
            inFlight.decrementAndGet();
            return chunk;
        });

        // when
        FinancialReports reports = generator.generate(STORE, FROM, TO);

        // then
        assertThat(reports.ownSources().getTotalNumberOfOrders()).isEqualTo(1000);
        assertThat(maxInFlight.get()).isEqualTo(4);
    }

    @Test
    void skipsAnIndexEntryWhoseOrderIsNoLongerFound() {
        // given
        order("o1", LocalDateTime.of(2026, 9, 1, 10, 0), false, 123, 80);
        order("o3", LocalDateTime.of(2026, 9, 1, 12, 0), false, 123, 80);
        when(ordersRepository.findAllPastOrders(FROM, TO, STORE)).thenReturn(List.of(
                index("o1"), index("gone"), index("o3")));
        when(deliveriesRepository.findAll(eq(STORE), any(), any())).thenReturn(List.of());

        // when
        FinancialReports reports = generator.generate(STORE, FROM, TO);

        // then
        assertThat(reports.ownSources().getTotalNumberOfOrders()).isEqualTo(2);
        assertThat(reports.ownSources().getTotalPrice()).isCloseTo(200, within(0.01));
    }

    @Test
    void anOrderTheIndexAlreadyKnowsAsCancelledIsNotReadAtAll() {
        // given
        order("sold", LocalDateTime.of(2026, 9, 1, 10, 0), false, 123, 80);
        order("cancelled", LocalDateTime.of(2026, 9, 1, 11, 0), false, 123, 80);
        orders.get(1).setStatus(OrderStatus.Cancelled);
        when(ordersRepository.findAllPastOrders(FROM, TO, STORE)).thenReturn(List.of(
                index("sold"), index("cancelled", OrderStatus.Cancelled)));
        when(deliveriesRepository.findAll(eq(STORE), any(), any())).thenReturn(List.of());

        // when
        FinancialReports reports = generator.generate(STORE, FROM, TO);

        // then
        assertThat(reports.ownSources().getTotalNumberOfOrders()).isEqualTo(1);
        verify(ordersRepository).findByIds(STORE, List.of("sold"));
    }

    @Test
    void leavesCancelledOrdersOutOfTheCountsTheSalesAndTheDays() {
        // given: one sold order, and one cancelled in each channel, one of them with a payment fee recorded
        order("sold", LocalDateTime.of(2026, 9, 1, 10, 0), false, 123, 80);
        order("cancelled", LocalDateTime.of(2026, 9, 1, 11, 0), false, 123, 80);
        order("cancelled-mp", LocalDateTime.of(2026, 9, 1, 12, 0), true, 246, 160);
        Payment payment = new Payment(PaymentSource.OnlinePayment);
        payment.setFee(5);
        orders.get(1).setPayments(new ArrayList<>(List.of(payment)));
        orders.get(1).setStatus(OrderStatus.Cancelled);
        orders.get(2).setStatus(OrderStatus.Cancelled);
        when(ordersRepository.findAllPastOrders(FROM, TO, STORE)).thenReturn(List.of(
                index("sold"), index("cancelled"), index("cancelled-mp")));
        when(deliveriesRepository.findAll(eq(STORE), any(), any())).thenReturn(List.of());

        // when
        FinancialReports reports = generator.generate(STORE, FROM, TO);

        // then
        assertThat(reports.ownSources().getTotalNumberOfOrders()).isEqualTo(1);
        assertThat(reports.ownSources().getTotalPrice()).isCloseTo(100, within(0.01));
        assertThat(reports.ownSources().getTotalProfit()).isCloseTo(20, within(0.01));
        assertThat(reports.marketplace().getTotalNumberOfOrders()).isZero();
        assertThat(reports.days().get(0).ownOrders()).isEqualTo(1);
        assertThat(reports.days().get(0).marketplaceOrders()).isZero();
        verify(orderItemsRepository).findByOrderIds(List.of("sold"));
    }

    @Test
    void failsTheWholeReportWhenAnItemsChunkFails() {
        // given
        order("o1", LocalDateTime.of(2026, 9, 1, 10, 0), false, 123, 80);
        when(ordersRepository.findAllPastOrders(FROM, TO, STORE)).thenReturn(List.of(index("o1")));
        IllegalStateException failure = new IllegalStateException("dynamo down");
        when(orderItemsRepository.findByOrderIds(anyList())).thenThrow(failure);

        // when / then
        assertThatThrownBy(() -> generator.generate(STORE, FROM, TO)).isSameAs(failure);
    }

    @Test
    void asksForDeliveriesUpToTheLastInstantOfTheEndDay() {
        // given
        when(ordersRepository.findAllPastOrders(FROM, TO, STORE)).thenReturn(List.of());
        when(deliveriesRepository.findAll(eq(STORE), any(), any())).thenReturn(List.of());

        // when
        generator.generate(STORE, FROM, TO);

        // then
        verify(deliveriesRepository).findAll(STORE, FROM.atStartOfDay(), TO.atTime(LocalTime.MAX));
    }

    private void order(String id, LocalDateTime orderedAt, boolean marketplace, double grossPrice, double netCost) {
        Order order = new Order();
        order.setOrderId(id);
        order.setOrderedAt(orderedAt);
        if (marketplace) {
            order.setSource(new OrderSource("Allegro", OrderSourceType.Marketplace));
            order.setExternalOrderId("ext-" + id);
        } else {
            order.setSource(new OrderSource("Sklep", OrderSourceType.WebStore));
        }
        OrderItem item = new OrderItem(id, "GPU", "Card", 1, grossPrice, "sku", false);
        item.setCost(netCost);
        orders.add(order);
        items.put(id, List.of(item));
    }

    private OrderIndexEntry index(String id) {
        return index(id, OrderStatus.Completed);
    }

    private OrderIndexEntry index(String id, OrderStatus status) {
        return new OrderIndexEntry(STORE, id, "a@b.pl", LocalDateTime.of(2026, 9, 1, 0, 0), status, null);
    }

    private Delivery delivery(String provider, double shipping, double payment) {
        Delivery delivery = new Delivery();
        delivery.setProvider(provider);
        delivery.setShippingCost(shipping);
        delivery.setPaymentCost(payment);
        return delivery;
    }

    @Test
    void aReportAskedForAfterThePoolWasShutDownFailsInsteadOfWaiting() {
        // given
        order("o1", LocalDateTime.of(2026, 9, 1, 10, 0), false, 123, 80);
        when(ordersRepository.findAllPastOrders(FROM, TO, STORE)).thenReturn(List.of(index("o1")));
        generator.shutdown();

        // when / then
        assertThatThrownBy(() -> generator.generate(STORE, FROM, TO)).isInstanceOf(RejectedExecutionException.class);
    }
}
