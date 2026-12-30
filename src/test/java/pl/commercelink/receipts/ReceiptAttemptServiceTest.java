package pl.commercelink.receipts;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import pl.commercelink.documents.Document;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.notifications.StoreNotificationService;
import pl.commercelink.invoicing.PersonalInvoiceTrigger;
import pl.commercelink.orders.Order;
import pl.commercelink.orders.OrderItemsRepository;
import pl.commercelink.orders.OrderLifecycle;
import pl.commercelink.orders.OrderStatus;
import pl.commercelink.orders.OrdersRepository;
import pl.commercelink.starter.dynamodb.OptimisticLockingExecutor;
import pl.commercelink.stores.IntegrationType;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoreNotification;
import pl.commercelink.stores.StoreNotificationType;
import pl.commercelink.stores.StoresRepository;

import java.time.Duration;
import java.time.LocalDate;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static pl.commercelink.receipts.ReceiptFixtures.*;

class ReceiptAttemptServiceTest {

    private final InMemoryReceiptAttemptStore attempts = new InMemoryReceiptAttemptStore();
    private final StoresRepository stores = mock(StoresRepository.class);
    private final OrdersRepository orders = mock(OrdersRepository.class);
    private final OrderItemsRepository orderItems = mock(OrderItemsRepository.class);
    private final ReceiptProviderFactory factory = mock(ReceiptProviderFactory.class);
    private final ReceiptWorkPublisher publisher = mock(ReceiptWorkPublisher.class);
    private final OrderLifecycle lifecycle = mock(OrderLifecycle.class);
    private final MutableClock clock = MutableClock.at("2026-09-23T13:00:00Z");
    private final FakeReceiptProvider provider = new FakeReceiptProvider();
    private final OptimisticLockingExecutor locking = mock(OptimisticLockingExecutor.class);
    private final ReceiptAlerts alerts = mock(ReceiptAlerts.class);
    private final PersonalInvoiceTrigger personalInvoiceTrigger = mock(PersonalInvoiceTrigger.class);
    private ReceiptAttemptService service;
    private Store store;
    private Order order;

    @BeforeEach
    void setUp() {
        store = new Store();
        store.setStoreId(STORE_ID);
        store.setConfigurationValue(IntegrationType.RECEIPT_PROVIDER, FakeReceiptProviderDescriptor.NAME);
        store.getReceiptConfiguration().enable(DELIVERED_AT.minusDays(1));
        order = b2cOrder(100.00);
        when(stores.findById(STORE_ID)).thenReturn(store);
        when(orders.findById(STORE_ID, ORDER_ID)).thenAnswer(i -> order);
        when(orderItems.findByOrderId(ORDER_ID)).thenReturn(items(item("Mysz", 1, 100.00, 1.23)));
        when(factory.getDescriptor(FakeReceiptProviderDescriptor.NAME)).thenReturn(new FakeReceiptProviderDescriptor());
        when(factory.get(any(Store.class), anyString())).thenReturn(provider);
        doAnswer(ReceiptAttemptServiceTest::modifyAndSave).when(locking).modifyAndSave(any(), any(), any());
        service = new ReceiptAttemptService(attempts, stores, orders, orderItems, factory,
                new ReceiptRequestConverter(), new ReceiptEligibility(factory), publisher, locking, lifecycle,
                alerts, personalInvoiceTrigger, clock);
    }

    // Mirrors the real OptimisticLockingExecutor: load, modify, save — used both as the default stub and, in one
    // test, as the second half of a stub chain whose first call throws (a failed order write).
    private static Object modifyAndSave(org.mockito.invocation.InvocationOnMock i) {
        Object entity = ((java.util.function.Supplier<?>) i.getArgument(0)).get();
        ((java.util.function.Consumer<Object>) i.getArgument(1)).accept(entity);
        ((java.util.function.Consumer<Object>) i.getArgument(2)).accept(entity);
        return entity;
    }

    @Test
    void automaticStartCreatesTheFirstAttemptWithAFrozenRequestAndWakesIt() {
        ReceiptAttempt attempt = service.startAutomatic(store, order).orElseThrow();

        assertThat(attempt.getReceiptKey()).isEqualTo(ORDER_ID + ":R1");
        assertThat(attempt.getState()).isEqualTo(ReceiptAttemptState.ISSUING);
        assertThat(attempt.getProvider()).isEqualTo(FakeReceiptProviderDescriptor.NAME);
        assertThat(ReceiptSnapshotJson.read(attempt.getRequestSnapshot()).lines()).hasSize(1);
        assertThat(attempt.getNextCheckAt()).isEqualTo(clock.instant());
        verify(publisher).publishDue(any(ReceiptAttempt.class));
        assertThat(provider.issueCalls.get()).isZero();
    }

    @Test
    void automaticStartNeverCreatesASecondAttempt() {
        service.startAutomatic(store, order);

        assertThat(service.startAutomatic(store, order)).isEmpty();
        assertThat(attempts.all()).hasSize(1);
    }

    @Test
    void dataErrorsCreateABlockedAttemptThatStillWakesForTheAlert() {
        order.getBillingDetails().setEmail(null);
        order.setEmail(null);

        ReceiptAttempt attempt = service.startAutomatic(store, order).orElseThrow();

        assertThat(attempt.getState()).isEqualTo(ReceiptAttemptState.BLOCKED);
        assertThat(attempt.getBlockedReason()).isEqualTo(ReceiptBlockReason.MISSING_EMAIL.name());
        assertThat(attempt.isScheduled()).isTrue();
    }

    @Test
    void automaticStartOfAPosSaleWithTheStoresEmailBlocksInsteadOfMailingTheStore() {
        // given
        withStoreEmail(store);
        order = posOrder(100.00);

        // when
        ReceiptAttempt attempt = service.startAutomatic(store, order).orElseThrow();

        // then
        assertThat(attempt.getState()).isEqualTo(ReceiptAttemptState.BLOCKED);
        assertThat(attempt.getBlockedReason()).isEqualTo(ReceiptBlockReason.POS_NO_CUSTOMER_EMAIL.name());
    }

    @Test
    void manualEReceiptOfAPosSaleWithTheStoresEmailIsRefusedBeforeAnyAttemptIsCreated() {
        // given
        withStoreEmail(store);
        order = posOrder(100.00);

        // when / then: no blocked attempt, no bell alert, nothing queued — the order page greys "E-paragon" for this
        assertThatThrownBy(() -> service.issueManually(STORE_ID, ORDER_ID, "operator"))
                .isInstanceOf(ReceiptActionException.class)
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo(ReceiptAttemptService.POS_NEEDS_EMAIL);
        assertThat(service.issueRefusal(STORE_ID, ORDER_ID)).isEqualTo(ReceiptAttemptService.POS_NEEDS_EMAIL);
        assertThat(attempts.all()).isEmpty();
        verify(publisher, never()).publishDue(any());
        assertThat(provider.issueCalls.get()).isZero();
    }

    @Test
    void reissueOfAPosSaleWithoutTheCustomersEmailIsRefusedBeforeAnyAttemptIsCreated() {
        // given: the automatic attempt blocked for the missing e-mail
        withStoreEmail(store);
        order = posOrder(100.00);
        ReceiptAttempt first = service.startAutomatic(store, order).orElseThrow();

        // when / then
        assertThatThrownBy(() -> service.reissue(STORE_ID, ORDER_ID, "operator"))
                .isInstanceOf(ReceiptActionException.class)
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo(ReceiptAttemptService.POS_NEEDS_EMAIL);
        assertThat(service.reissueRefusal(STORE_ID, ORDER_ID)).isEqualTo(ReceiptAttemptService.POS_NEEDS_EMAIL);
        assertThat(attempts.all()).extracting(ReceiptAttempt::getReceiptKey).containsExactly(first.getReceiptKey());
        // the blocked attempt keeps its bell alert: nothing superseded it
        verify(alerts, never()).resolve(any());
    }

    @Test
    void reissueOfAPosSaleGoesAheadOnceTheCustomersEmailIsEntered() {
        // given
        withStoreEmail(store);
        order = posOrder(100.00);
        service.startAutomatic(store, order);
        order.getBillingDetails().setEmail("klient@example.com");

        // when
        ReceiptAttempt second = service.reissue(STORE_ID, ORDER_ID, "operator");

        // then
        assertThat(second.getAttemptNo()).isEqualTo(2);
        assertThat(second.getState()).isEqualTo(ReceiptAttemptState.ISSUING);
        assertThat(ReceiptAttemptService.reissueConfirmMessageKey(order))
                .isEqualTo("receipts.action.reissue.confirm.message.pos");
    }

    @Test
    void reconcileResolvesDeadAttemptAlertsWhenTheOrderHasItsClosingDocument() {
        // given: the cash register receipt was typed in after the e-receipts stopped
        ReceiptAttempt blocked = storedAttempt(1, ReceiptAttemptState.BLOCKED);
        ReceiptAttempt failed = storedAttempt(2, ReceiptAttemptState.FAILED);
        ReceiptAttempt fiscalised = storedAttempt(3, ReceiptAttemptState.FISCALISED);
        order.addDocument(new Document(null, "KASA/1", null, DocumentType.Receipt, LocalDate.of(2026, 9, 29)));

        // when
        service.reconcileDeadAttemptAlerts(order);

        // then: the dead ones ask for nothing; a live attempt keeps its alert (its e-mail may still need sending)
        verify(alerts).resolve(argThat(a -> a.getReceiptKey().equals(blocked.getReceiptKey())));
        verify(alerts).resolve(argThat(a -> a.getReceiptKey().equals(failed.getReceiptKey())));
        verify(alerts, never()).resolve(argThat(a -> a.getReceiptKey().equals(fiscalised.getReceiptKey())));
        verify(alerts, never()).republish(any(), any());
    }

    @Test
    void reconcileResolvesDeadAttemptAlertsOfACancelledOrder() {
        // given: nothing fiscalised, and the order was cancelled since
        ReceiptAttempt failed = storedAttempt(1, ReceiptAttemptState.FAILED);
        order.setStatus(OrderStatus.Cancelled);

        // when
        service.reconcileDeadAttemptAlerts(order);

        // then
        verify(alerts).resolve(argThat(a -> a.getReceiptKey().equals(failed.getReceiptKey())));
        verify(alerts, never()).republish(any(), any());
    }

    @Test
    void reconcileKeepsTheAlertOfAFiscalisedReceiptOnACancelledOrder() {
        // given: fiscalised, its document not attached yet; the order cancelled
        ReceiptAttempt fiscalised = storedAttempt(1, ReceiptAttemptState.FISCALISED);
        order.setStatus(OrderStatus.Cancelled);

        // when
        service.reconcileDeadAttemptAlerts(order);

        // then: a registered sale still needs its document and e-mail; only dead attempts are settled
        verify(alerts, never()).resolve(argThat(a -> a.getReceiptKey().equals(fiscalised.getReceiptKey())));
    }

    @Test
    void reconcileRaisesTheNewestDeadAttemptAlertAgainOnceTheClosingDocumentIsGone() {
        // given: a blocked attempt whose alert the typed receipt had closed; the receipt was unpinned since
        ReceiptAttempt blocked = storedAttempt(1, ReceiptAttemptState.BLOCKED);
        when(alerts.republish(any(), eq(ReceiptAttention.BLOCKED))).thenReturn(true);

        // when
        service.reconcileDeadAttemptAlerts(order);

        // then: the bell asks again, as the order page does, and the reason raised is stored with the attempt
        verify(alerts).republish(argThat(a -> a.getReceiptKey().equals(blocked.getReceiptKey())),
                eq(ReceiptAttention.BLOCKED));
        verify(alerts, never()).resolve(any());
        assertThat(attempts.find(STORE_ID, blocked.getReceiptKey()).orElseThrow().getAttention())
                .isEqualTo(ReceiptAttention.BLOCKED.name());
    }

    @Test
    void reconcileLeavesSupersededAttemptsResolved() {
        // given: R1 failed and was superseded by "Wystaw ponownie", whose R2 blocked in turn
        ReceiptAttempt failed = storedAttempt(1, ReceiptAttemptState.FAILED);
        ReceiptAttempt blocked = storedAttempt(2, ReceiptAttemptState.BLOCKED);

        // when
        service.reconcileDeadAttemptAlerts(order);

        // then: only the newest attempt asks for anything
        verify(alerts).republish(argThat(a -> a.getReceiptKey().equals(blocked.getReceiptKey())),
                eq(ReceiptAttention.BLOCKED));
        verify(alerts, never()).republish(argThat(a -> a.getReceiptKey().equals(failed.getReceiptKey())), any());
    }

    @Test
    void reconcileLeavesALiveAttemptToTheProcessor() {
        // given: R1 failed, R2 is being issued
        storedAttempt(1, ReceiptAttemptState.FAILED);
        storedAttempt(2, ReceiptAttemptState.ISSUING);

        // when
        service.reconcileDeadAttemptAlerts(order);

        // then
        verify(alerts, never()).republish(any(), any());
        verify(alerts, never()).resolve(any());
    }

    @Test
    void reconcileNeverThrows() {
        // given
        storedAttempt(1, ReceiptAttemptState.BLOCKED);
        when(alerts.republish(any(), any())).thenThrow(new IllegalStateException("notifications down"));

        // when / then
        assertThatCode(() -> service.reconcileDeadAttemptAlerts(order))
                .doesNotThrowAnyException();
    }

    private ReceiptAttempt storedAttempt(int no, ReceiptAttemptState state) {
        ReceiptAttempt attempt = new ReceiptAttempt();
        attempt.setStoreId(STORE_ID);
        attempt.setOrderId(ORDER_ID);
        attempt.setReceiptKey(ORDER_ID + ":R" + no);
        attempt.setAttemptNo(no);
        attempt.setState(state);
        attempts.create(attempt);
        return attempt;
    }

    @Test
    void providerThatCannotBeCreatedBlocksTheAttempt() {
        when(factory.get(any(Store.class), anyString())).thenThrow(new IllegalStateException("no secret"));

        assertThat(service.startAutomatic(store, order).orElseThrow().getBlockedReason())
                .isEqualTo(ReceiptBlockReason.PROVIDER_UNAVAILABLE.name());
    }

    @Test
    void aMissingAdapterBlocksTheAttemptAsProviderUnavailable() {
        // The adapter is not on the classpath: providerFactory.get() returns null (no descriptor) rather than
        // throwing. Before the fix this null reached ReceiptRequestConverter.convert() and NPE'd there.
        when(factory.get(any(Store.class), anyString())).thenReturn(null);

        ReceiptAttempt attempt = service.startAutomatic(store, order).orElseThrow();

        assertThat(attempt.getState()).isEqualTo(ReceiptAttemptState.BLOCKED);
        assertThat(attempt.getBlockedReason()).isEqualTo(ReceiptBlockReason.PROVIDER_UNAVAILABLE.name());
    }

    @Test
    void reissueIsRefusedWhenTheAdapterIsMissingEvenThoughAProviderNameIsConfigured() {
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, ORDER_ID + ":R1", a -> {
            a.setState(ReceiptAttemptState.FAILED);
            return true;
        });
        store.setConfigurationValue(IntegrationType.RECEIPT_PROVIDER, "uninstalled-adapter");
        // factory.getDescriptor("uninstalled-adapter") is unstubbed, so the mock returns null: the adapter is gone.

        assertThatThrownBy(() -> service.reissue(STORE_ID, ORDER_ID, "operator"))
                .isInstanceOf(ReceiptActionException.class)
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.reissue.noProvider");
    }

    @Test
    void reissueIsRefusedWhenTheOrderHasNoAttemptsYet() {
        assertThatThrownBy(() -> service.reissue(STORE_ID, ORDER_ID, "operator"))
                .isInstanceOf(ReceiptActionException.class)
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.reissue.none");
    }

    @Test
    void reissueIsRefusedWhileAnAttemptIsAlive() {
        service.startAutomatic(store, order);

        assertThatThrownBy(() -> service.reissue(STORE_ID, ORDER_ID, "operator"))
                .isInstanceOf(ReceiptActionException.class)
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.reissue.live");
    }

    @Test
    void reissueAfterAFailureCreatesTheNextKey() {
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, ORDER_ID + ":R1", a -> {
            a.setState(ReceiptAttemptState.FAILED);
            return true;
        });

        ReceiptAttempt second = service.reissue(STORE_ID, ORDER_ID, "operator");

        assertThat(second.getReceiptKey()).isEqualTo(ORDER_ID + ":R2");
        assertThat(second.getAttemptNo()).isEqualTo(2);
        assertThat(second.getCreatedBy()).isEqualTo("operator");
    }

    @Test
    void reissueResolvesTheBellAlertOfEveryEarlierDeadAttempt() {
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, ORDER_ID + ":R1", a -> {
            a.setState(ReceiptAttemptState.FAILED);
            return true;
        });

        service.reissue(STORE_ID, ORDER_ID, "operator");

        verify(alerts).resolve(argThat(a -> a.getReceiptKey().equals(ORDER_ID + ":R1")));
    }

    @Test
    void reissueResolvesEveryEarlierDeadAttemptNotJustTheLatest() {
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, ORDER_ID + ":R1", a -> {
            a.setState(ReceiptAttemptState.FAILED);
            return true;
        });
        service.reissue(STORE_ID, ORDER_ID, "operator");
        attempts.update(STORE_ID, ORDER_ID + ":R2", a -> {
            a.setState(ReceiptAttemptState.BLOCKED);
            return true;
        });
        clearInvocations(alerts);

        service.reissue(STORE_ID, ORDER_ID, "operator");

        verify(alerts).resolve(argThat(a -> a.getReceiptKey().equals(ORDER_ID + ":R1")));
        verify(alerts).resolve(argThat(a -> a.getReceiptKey().equals(ORDER_ID + ":R2")));
    }

    @Test
    void doubleClickedReissueCreatesExactlyOneAttempt() throws Exception {
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, ORDER_ID + ":R1", a -> {
            a.setState(ReceiptAttemptState.FAILED);
            return true;
        });
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Callable<Object> click = () -> {
            try {
                return service.reissue(STORE_ID, ORDER_ID, "operator");
            } catch (ReceiptActionException e) {
                return e;
            }
        };
        Future<Object> first = pool.submit(click);
        Future<Object> second = pool.submit(click);
        first.get();
        second.get();
        pool.shutdownNow();

        assertThat(attempts.findByOrder(STORE_ID, ORDER_ID)).extracting(ReceiptAttempt::getReceiptKey)
                .containsExactly(ORDER_ID + ":R1", ORDER_ID + ":R2");
    }

    @Test
    void reissueIsRefusedForAnOrderThatGotAnotherDocument() {
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, ORDER_ID + ":R1", a -> {
            a.setState(ReceiptAttemptState.BLOCKED);
            return true;
        });
        order.addDocument(new pl.commercelink.documents.Document("x", "FV/1", null,
                pl.commercelink.documents.DocumentType.InvoicePersonal));

        assertThatThrownBy(() -> service.reissue(STORE_ID, ORDER_ID, "operator"))
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.reissue.notEligible");
    }

    @Test
    void manualIssueCreatesTheFirstAttemptBeforeDeliveryAndWithAutomationSwitchedOff() {
        order.setStatus(pl.commercelink.orders.OrderStatus.Shipping);
        order.getShipments().forEach(s -> s.setDeliveredAt(null));
        store.getReceiptConfiguration().disable();

        assertThat(service.canIssueManually(store, order)).isTrue();
        ReceiptAttempt attempt = service.issueManually(STORE_ID, ORDER_ID, "operator");

        assertThat(attempt.getReceiptKey()).isEqualTo(ORDER_ID + ":R1");
        assertThat(attempt.getState()).isEqualTo(ReceiptAttemptState.ISSUING);
        assertThat(attempt.getCreatedBy()).isEqualTo("operator");
        verify(publisher).publishDue(attempt);
        assertThat(service.startAutomatic(store, order)).isEmpty();
    }

    @Test
    void manualIssueIsRefusedOnceTheOrderHasAnAttempt() {
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, ORDER_ID + ":R1", a -> {
            a.setState(ReceiptAttemptState.FAILED);
            return true;
        });

        assertThat(service.canIssueManually(store, order)).isFalse();
        assertThatThrownBy(() -> service.issueManually(STORE_ID, ORDER_ID, "operator"))
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.issue.exists");
        assertThat(attempts.all()).hasSize(1);
    }

    @Test
    void manualIssueIsRefusedForAnOrderThatAlreadyHasAReceiptDocument() {
        order.addDocument(new pl.commercelink.documents.Document("x", "PAR/1", null,
                pl.commercelink.documents.DocumentType.Receipt));

        assertThat(service.canIssueManually(store, order)).isFalse();
        assertThatThrownBy(() -> service.issueManually(STORE_ID, ORDER_ID, "operator"))
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.reissue.notEligible");
        assertThat(attempts.all()).isEmpty();
    }

    @Test
    void manualIssueIsRefusedWithoutAReceiptProvider() {
        store.setConfigurationValue(IntegrationType.RECEIPT_PROVIDER, "uninstalled-adapter");

        assertThat(service.canIssueManually(store, order)).isFalse();
        assertThatThrownBy(() -> service.issueManually(STORE_ID, ORDER_ID, "operator"))
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.reissue.noProvider");
    }

    @Test
    void manualReceiptIsBlockedWhileAnAttemptOwnsTheReceiptIncludingAfterAManualClose() {
        assertThat(service.blocksManualReceipt(STORE_ID, ORDER_ID)).isFalse();
        service.startAutomatic(store, order);

        for (ReceiptAttemptState state : ReceiptAttemptState.values()) {
            attempts.update(STORE_ID, ORDER_ID + ":R1", a -> {
                a.setState(state);
                return true;
            });
            assertThat(service.blocksManualReceipt(STORE_ID, ORDER_ID)).as(state.name())
                    .isEqualTo(!state.isDead());
        }
    }

    @Test
    void theOrderStateAnswersAsTheSeparateQueriesFromOneReadOfTheAttempts() {
        // given: no attempt yet — E-paragon may be issued, nothing owns the receipt, nothing is locked
        ReceiptAttemptStore counting = org.mockito.Mockito.spy(attempts);
        ReceiptAttemptService countingService = new ReceiptAttemptService(counting, stores, orders, orderItems, factory,
                new ReceiptRequestConverter(), new ReceiptEligibility(factory), publisher, locking, lifecycle,
                alerts, personalInvoiceTrigger, clock);
        ReceiptOrderState none = countingService.orderState(store, order, alerts, java.util.Locale.ENGLISH);

        // when: an attempt starts issuing
        service.startAutomatic(store, order);
        org.mockito.Mockito.clearInvocations(counting);
        ReceiptOrderState issuing = countingService.orderState(store, order, alerts, java.util.Locale.ENGLISH);

        // then
        assertThat(none.canIssueManually()).isTrue();
        assertThat(none.blocksManualReceipt()).isFalse();
        assertThat(none.locksOrder(order)).isFalse();
        assertThat(none.view().isEmpty()).isTrue();
        verify(counting, org.mockito.Mockito.times(1)).findByOrder(STORE_ID, ORDER_ID);
        assertThat(issuing.canIssueManually()).isEqualTo(service.canIssueManually(store, order)).isFalse();
        assertThat(issuing.blocksManualReceipt()).isEqualTo(service.blocksManualReceipt(STORE_ID, ORDER_ID)).isTrue();
        assertThat(issuing.locksOrder(order)).isEqualTo(service.locksOrder(order)).isTrue();
        assertThat(issuing.view().rows()).extracting(ReceiptOrderView.Row::key).containsExactly(ORDER_ID + ":R1");
        assertThat(issuing.attemptOfDocument(ORDER_ID + ":R1")).isPresent();
    }

    @Test
    void theOrderIsLockedWhileAnAttemptOwnsTheReceiptUntilItsDocumentMakesTheOrderInvoiced() {
        // given
        service.startAutomatic(store, order);

        for (ReceiptAttemptState state : ReceiptAttemptState.values()) {
            attempts.update(STORE_ID, ORDER_ID + ":R1", a -> {
                a.setState(state);
                return true;
            });
            // then: a dead attempt locks nothing; any other owns the frozen sale
            assertThat(service.locksOrder(order)).as(state.name()).isEqualTo(!state.isDead());
        }
        order.addDocument(new pl.commercelink.documents.Document(ORDER_ID + ":R1", "PAR/1", null,
                pl.commercelink.documents.DocumentType.Receipt));
        // the document is on the order: the invoiced locks take over
        assertThat(service.locksOrder(order)).isFalse();
    }

    @Test
    void closeManuallyAttachesTheOperatorsDocumentAndStopsPolling() {
        service.startAutomatic(store, order);

        service.closeManually(STORE_ID, ORDER_ID + ":R1", "PAR/1/09", "https://paragony.pl/x", "operator");

        ReceiptAttempt closed = attempts.find(STORE_ID, ORDER_ID + ":R1").orElseThrow();
        assertThat(closed.getState()).isEqualTo(ReceiptAttemptState.CLOSED_MANUALLY);
        assertThat(closed.isScheduled()).isFalse();
        assertThat(order.getClosingDocument()).get().satisfies(d -> {
            assertThat(d.getId()).isEqualTo(ORDER_ID + ":R1");
            assertThat(d.getNumber()).isEqualTo("PAR/1/09");
        });
        verify(lifecycle).update(order);
    }

    @Test
    void closeManuallyReportsTheReceiptForThePersonalInvoiceOnce() {
        // given
        service.startAutomatic(store, order);
        service.closeManually(STORE_ID, ORDER_ID + ":R1", "PAR/1/09", null, "operator");

        // when: the same close is repeated, the document is already on the order
        service.closeManually(STORE_ID, ORDER_ID + ":R1", "PAR/1/09", null, "operator");

        // then
        verify(personalInvoiceTrigger).onReceiptAttached(order);
    }

    @Test
    void closeManuallyIsRefusedWhileTheProviderIsBeingCalled() {
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, ORDER_ID + ":R1", a -> {
            a.setLeaseUntil(clock.instant().plus(Duration.ofMinutes(5)));
            return true;
        });

        assertThatThrownBy(() -> service.closeManually(STORE_ID, ORDER_ID + ":R1", "1", null, "operator"))
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.close.busy");
    }

    @Test
    void closeManuallyRejectsALinkThatDoesNotLookLikeAUrl() {
        service.startAutomatic(store, order);

        assertThatThrownBy(() -> service.closeManually(STORE_ID, ORDER_ID + ":R1", "1", "javascript:alert(1)", "operator"))
                .isInstanceOf(ReceiptActionException.class)
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.close.invalidLink");
        assertThat(attempts.find(STORE_ID, ORDER_ID + ":R1").orElseThrow().getState())
                .isEqualTo(ReceiptAttemptState.ISSUING);
        verifyNoInteractions(locking);
    }

    @Test
    void closeManuallyAcceptsAnUppercaseHttpsLinkAndABlankOne() {
        service.startAutomatic(store, order);

        service.closeManually(STORE_ID, ORDER_ID + ":R1", "1", "HTTPS://Paragony.pl/x", "operator");

        assertThat(attempts.find(STORE_ID, ORDER_ID + ":R1").orElseThrow().getState())
                .isEqualTo(ReceiptAttemptState.CLOSED_MANUALLY);
    }

    @Test
    void closeManuallyRejectsABlankNumber() {
        service.startAutomatic(store, order);

        assertThatThrownBy(() -> service.closeManually(STORE_ID, ORDER_ID + ":R1", "   ", null, "operator"))
                .isInstanceOf(ReceiptActionException.class)
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.close.numberRequired");
        assertThat(attempts.find(STORE_ID, ORDER_ID + ":R1").orElseThrow().getState())
                .isEqualTo(ReceiptAttemptState.ISSUING);
        verifyNoInteractions(locking);
    }

    @Test
    void closeManuallyRetriesTheOrderStepAfterAFailedSaveWithoutDuplicatingTheDocument() {
        service.startAutomatic(store, order);
        doThrow(new RuntimeException("write conflict"))
                .doAnswer(ReceiptAttemptServiceTest::modifyAndSave)
                .when(locking).modifyAndSave(any(), any(), any());

        // first call: the attempt is closed, but the order write fails
        assertThatThrownBy(() -> service.closeManually(STORE_ID, ORDER_ID + ":R1", "PAR/1", null, "operator"))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("write conflict");
        ReceiptAttempt afterFirstCall = attempts.find(STORE_ID, ORDER_ID + ":R1").orElseThrow();
        assertThat(afterFirstCall.getState()).isEqualTo(ReceiptAttemptState.CLOSED_MANUALLY);
        assertThat(afterFirstCall.getReceiptNumber()).isEqualTo("PAR/1");
        assertThat(order.getDocuments()).isEmpty();
        Long versionAfterFirstCall = afterFirstCall.getVersion();

        // retry with the same number: the attempt is not touched again, only the order step is redone
        service.closeManually(STORE_ID, ORDER_ID + ":R1", "PAR/1", null, "operator");

        assertThat(order.getDocuments()).hasSize(1);
        assertThat(order.getDocuments().get(0).getNumber()).isEqualTo("PAR/1");
        assertThat(attempts.find(STORE_ID, ORDER_ID + ":R1").orElseThrow().getVersion()).isEqualTo(versionAfterFirstCall);
        verify(locking, times(2)).modifyAndSave(any(), any(), any());
    }

    @Test
    void closeManuallyRefusesARetryWithADifferentNumberThanTheOneAlreadyClosedWith() {
        service.startAutomatic(store, order);
        service.closeManually(STORE_ID, ORDER_ID + ":R1", "PAR/1", null, "operator");

        assertThatThrownBy(() -> service.closeManually(STORE_ID, ORDER_ID + ":R1", "PAR/2", null, "operator"))
                .isInstanceOf(ReceiptActionException.class)
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.close.notHung");
    }

    @Test
    void closeManuallyIsRefusedForAFiscalisedAttempt() {
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, ORDER_ID + ":R1", a -> {
            a.setState(ReceiptAttemptState.FISCALISED);
            return true;
        });

        assertThatThrownBy(() -> service.closeManually(STORE_ID, ORDER_ID + ":R1", "1", null, "operator"))
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.close.notHung");
    }

    @Test
    void checkNowWakesAScheduledAttempt() {
        service.startAutomatic(store, order);
        clearInvocations(publisher);

        service.checkNow(STORE_ID, ORDER_ID + ":R1");

        verify(publisher).publishNow(STORE_ID, ORDER_ID + ":R1");
    }

    @Test
    void resendEmailClearsTheClaimResolvesTheAlertAndWakesTheAttempt() {
        String key = ORDER_ID + ":R1";
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, key, a -> {
            a.setState(ReceiptAttemptState.FISCALISED);
            a.setDocumentUrl("https://paragony.pl/x");
            a.setEmailClaimedAt(clock.instant());
            a.unschedule();
            return true;
        });
        clearInvocations(publisher);

        service.resendEmail(STORE_ID, ORDER_ID, key, "operator");

        ReceiptAttempt attempt = attempts.find(STORE_ID, key).orElseThrow();
        assertThat(attempt.getEmailClaimedAt()).isNull();
        assertThat(attempt.isScheduled()).isTrue();
        verify(alerts).resolve(argThat(a -> a.getReceiptKey().equals(key)));
        verify(publisher).publishNow(STORE_ID, key);
    }

    @Test
    void aResentMailThatFailsAgainRaisesTheBellAgain() {
        // The bell is resolved by the resend; if the stored attention stayed EMAIL_NOT_SENT, the next sync would
        // see "no change" and the operator would never hear that the resent mail failed too.
        StoreNotificationService notifications = mock(StoreNotificationService.class);
        StaticMessageSource messages = new StaticMessageSource();
        ReceiptAlerts realAlerts = new ReceiptAlerts(notifications, messages, factory);
        service = new ReceiptAttemptService(attempts, stores, orders, orderItems, factory,
                new ReceiptRequestConverter(), new ReceiptEligibility(factory), publisher, locking, lifecycle,
                realAlerts, personalInvoiceTrigger, clock);
        String key = ORDER_ID + ":R1";
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, key, a -> {
            a.setState(ReceiptAttemptState.FISCALISED);
            a.setDocumentUrl("https://paragony.pl/x");
            a.setEmailClaimedAt(clock.instant());
            a.setAttention(ReceiptAttention.EMAIL_NOT_SENT.name());
            a.unschedule();
            return true;
        });

        service.resendEmail(STORE_ID, ORDER_ID, key, "operator");
        // ReceiptEffects claims the e-mail again and the send fails again: claimed, never sent.
        attempts.update(STORE_ID, key, a -> {
            a.setEmailClaimedAt(clock.instant());
            return true;
        });
        ReceiptAttempt failedAgain = attempts.find(STORE_ID, key).orElseThrow();

        assertThat(realAlerts.sync(failedAgain, ReceiptAttentionEvaluator.evaluate(failedAgain, clock.instant())))
                .isTrue();
        verify(notifications).publish(eq(STORE_ID), argThat((StoreNotification n) ->
                n.getType() == StoreNotificationType.RECEIPT_ATTENTION && key.equals(n.getObject())));
        assertThat(failedAgain.getAttention()).isEqualTo(ReceiptAttention.EMAIL_NOT_SENT.name());
    }

    @Test
    void resendEmailOfAnAttemptWithNoFailedMailIsRefusedAndLeavesItsAlertAlone() {
        // An ISSUING attempt has no e-mail claim at all; before, the declined update still "succeeded" and went on
        // to resolve the attempt's bell (e.g. ISSUING_UNKNOWN) for good.
        String key = ORDER_ID + ":R1";
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, key, a -> {
            a.setAttention(ReceiptAttention.ISSUING_UNKNOWN.name());
            return true;
        });
        clearInvocations(publisher);

        assertThatThrownBy(() -> service.resendEmail(STORE_ID, ORDER_ID, key, "operator"))
                .isInstanceOf(ReceiptActionException.class)
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.resendEmail.notEligible");
        verifyNoInteractions(alerts);
        verify(publisher, never()).publishNow(any(), any());
        assertThat(attempts.find(STORE_ID, key).orElseThrow().getAttention())
                .isEqualTo(ReceiptAttention.ISSUING_UNKNOWN.name());
    }

    @Test
    void resendEmailIsRefusedWhileTheProcessorHoldsTheLeaseEvenThoughTheAttemptLooksFailed() {
        // The window ReceiptEffects.sendEmail's claim opens before the outcome is written: emailFailed() is true
        // (claimed, not yet sent) even though nothing has actually failed. Clearing the claim here would race the
        // in-flight send and could get the mail sent twice, so the lease must refuse this regardless of emailFailed().
        String key = ORDER_ID + ":R1";
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, key, a -> {
            a.setState(ReceiptAttemptState.FISCALISED);
            a.setDocumentUrl("https://paragony.pl/x");
            a.setEmailClaimedAt(clock.instant());
            a.setLeaseUntil(clock.instant().plus(Duration.ofMinutes(10)));
            return true;
        });

        assertThatThrownBy(() -> service.resendEmail(STORE_ID, ORDER_ID, key, "operator"))
                .isInstanceOf(ReceiptActionException.class)
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.resendEmail.busy");
        ReceiptAttempt attempt = attempts.find(STORE_ID, key).orElseThrow();
        assertThat(attempt.getEmailClaimedAt()).isNotNull();
        verifyNoInteractions(alerts);
        verify(publisher, never()).publishNow(any(), any());
    }

    @Test
    void resendEmailIsRefusedOnceTheMailWasActuallySent() {
        String key = ORDER_ID + ":R1";
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, key, a -> {
            a.setState(ReceiptAttemptState.FISCALISED);
            a.setDocumentUrl("https://paragony.pl/x");
            a.setEmailClaimedAt(clock.instant());
            a.setEmailSentAt(clock.instant());
            a.unschedule();
            return true;
        });

        assertThatThrownBy(() -> service.resendEmail(STORE_ID, ORDER_ID, key, "operator"))
                .isInstanceOf(ReceiptActionException.class)
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.resendEmail.notEligible");
        verifyNoInteractions(alerts);
        verify(publisher, never()).publishNow(any(), any());
    }

    @Test
    void resendEmailIsRefusedWhenTheMailWasSkippedByTheStore() {
        String key = ORDER_ID + ":R1";
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, key, a -> {
            a.setState(ReceiptAttemptState.FISCALISED);
            a.setDocumentUrl("https://paragony.pl/x");
            a.setEmailClaimedAt(clock.instant());
            a.setEmailSkippedAt(clock.instant());
            a.unschedule();
            return true;
        });

        assertThatThrownBy(() -> service.resendEmail(STORE_ID, ORDER_ID, key, "operator"))
                .isInstanceOf(ReceiptActionException.class)
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.resendEmail.notEligible");
    }

    @Test
    void resendEmailIsRefusedForAnotherOrdersKey() {
        String key = ORDER_ID + ":R1";
        service.startAutomatic(store, order);
        attempts.update(STORE_ID, key, a -> {
            a.setState(ReceiptAttemptState.FISCALISED);
            a.setDocumentUrl("https://paragony.pl/x");
            a.setEmailClaimedAt(clock.instant());
            a.unschedule();
            return true;
        });

        assertThatThrownBy(() -> service.resendEmail(STORE_ID, "some-other-order", key, "operator"))
                .isInstanceOf(ReceiptActionException.class)
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.notFound");
        verifyNoInteractions(alerts);
    }

    @Test
    void resendEmailIsRefusedWhenTheAttemptDoesNotExist() {
        assertThatThrownBy(() -> service.resendEmail(STORE_ID, ORDER_ID, ORDER_ID + ":R1", "operator"))
                .isInstanceOf(ReceiptActionException.class)
                .extracting(e -> ((ReceiptActionException) e).getMessageKey())
                .isEqualTo("receipts.action.notFound");
    }

    @Test
    void aBlockedPosSaleNeedsNothingOnThePageOnceTheCashRegistersReceiptIsTypedIn() {
        // given
        withStoreEmail(store);
        order = posOrder(100.00);
        service.startAutomatic(store, order);
        ReceiptOrderView.Row before = service.orderState(store, order, alerts, java.util.Locale.ENGLISH).view().rows().get(0);

        // when
        order.addDocument(new pl.commercelink.documents.Document("typed", "PAR/KASA/1", null,
                pl.commercelink.documents.DocumentType.Receipt));
        ReceiptOrderView.Row after = service.orderState(store, order, alerts, java.util.Locale.ENGLISH).view().rows().get(0);

        // then
        assertThat(before.settled()).isFalse();
        assertThat(before.statusTone()).isEqualTo("is-bad");
        assertThat(after.settled()).isTrue();
        assertThat(after.problem()).isNull();
        assertThat(after.statusTone()).isEqualTo("is-neutral");
    }
}
