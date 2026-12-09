package pl.commercelink.inventory.deliveries;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pl.commercelink.documents.Document;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.invoicing.api.Invoice;
import pl.commercelink.invoicing.api.Price;
import pl.commercelink.orders.Payment;
import pl.commercelink.web.dtos.InvoiceSyncPreview;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PerfectMatchInvoiceSyncTest {

    private static final String STORE = "store-1";
    private static final String DELIVERY = "11111111-aaaa";

    @Mock
    private DeliveriesRepository deliveriesRepository;
    @Mock
    private InvoiceSyncPreviewBuilder previewBuilder;
    @Mock
    private InvoiceLinkingService invoiceLinkingService;
    @Mock
    private InvoiceSyncService invoiceSyncService;

    @InjectMocks
    private PerfectMatchInvoiceSync sync;

    @Test
    void invoiceLinkedByHandIsSyncedWhenEverythingMatches() {
        // given
        Invoice invoice = invoice("inv-1", false);
        receivedDeliveryWith("inv-1");
        InvoiceSyncPreview preview = preview(50.0);
        when(previewBuilder.build(STORE, DELIVERY, "inv-1")).thenReturn(preview);
        when(invoiceSyncService.apply(STORE, preview)).thenReturn(true);

        // when
        Optional<PerfectMatchInvoiceSync.Outcome> outcome = sync.syncAfterManualLink(STORE, DELIVERY, List.of(invoice));

        // then
        assertThat(outcome).contains(PerfectMatchInvoiceSync.Outcome.SYNCED);
    }

    @Test
    void invoiceAlreadyApprovedInTheInvoicingSystemIsSyncedToo() {
        // given
        Invoice approved = new Invoice("inv-1", "FV/inv-1", null, Price.fromNet(100.0), null, "PLN", 1.0, false, null, List.of(), null, null, false, true);
        receivedDeliveryWith("inv-1");
        InvoiceSyncPreview preview = preview(50.0);
        when(previewBuilder.build(STORE, DELIVERY, "inv-1")).thenReturn(preview);
        when(invoiceSyncService.apply(STORE, preview)).thenReturn(true);

        // when
        Optional<PerfectMatchInvoiceSync.Outcome> outcome = sync.syncAfterManualLink(STORE, DELIVERY, List.of(approved));

        // then
        assertThat(outcome).contains(PerfectMatchInvoiceSync.Outcome.SYNCED);
    }

    @Test
    void invoiceOfAnotherPriceStaysLinkedForTheOperator() {
        // given
        receivedDeliveryWith("inv-1");
        when(previewBuilder.build(STORE, DELIVERY, "inv-1")).thenReturn(preview(50.01));

        // when
        Optional<PerfectMatchInvoiceSync.Outcome> outcome = sync.syncAfterManualLink(STORE, DELIVERY, List.of(invoice("inv-1", false)));

        // then
        assertThat(outcome).contains(PerfectMatchInvoiceSync.Outcome.NEEDS_REVIEW);
        verifyNoInteractions(invoiceSyncService);
    }

    @Test
    void paymentOnTheDeliveryThatDisagreesWithTheInvoiceIsNeverChanged() {
        // given
        Delivery delivery = receivedDeliveryWith("inv-1");
        delivery.addPayment(Payment.outgoingBankTransfer("FV/0", null, 50.0));

        // when
        Optional<PerfectMatchInvoiceSync.Outcome> outcome = sync.syncAfterManualLink(STORE, DELIVERY, List.of(invoice("inv-1", false)));

        // then
        assertThat(outcome).contains(PerfectMatchInvoiceSync.Outcome.NEEDS_REVIEW);
        verifyNoInteractions(previewBuilder, invoiceSyncService);
    }

    @Test
    void severalInvoicesAreLeftForTheOperator() {
        // given
        Delivery delivery = receivedDeliveryWith("inv-1");
        delivery.addDocument(new Document("inv-2", "FV/inv-2", null, DocumentType.InvoiceVat));

        // when
        Optional<PerfectMatchInvoiceSync.Outcome> foundTwo = sync.syncAfterManualLink(STORE, DELIVERY, List.of(invoice("inv-1", false), invoice("inv-2", false)));
        Optional<PerfectMatchInvoiceSync.Outcome> secondOfTheDelivery = sync.syncAfterManualLink(STORE, DELIVERY, List.of(invoice("inv-2", false)));

        // then
        assertThat(foundTwo).contains(PerfectMatchInvoiceSync.Outcome.NEEDS_REVIEW);
        assertThat(secondOfTheDelivery).contains(PerfectMatchInvoiceSync.Outcome.NEEDS_REVIEW);
        verifyNoInteractions(previewBuilder, invoiceSyncService);
    }

    @Test
    void deliveryWithAProvisionalNumberIsLeftForTheOperator() {
        // given
        Delivery delivery = receivedDeliveryWith("inv-1");
        delivery.setExternalDeliveryIdProvisional(true);

        // when
        Optional<PerfectMatchInvoiceSync.Outcome> outcome = sync.syncAfterManualLink(STORE, DELIVERY, List.of(invoice("inv-1", false)));

        // then
        assertThat(outcome).contains(PerfectMatchInvoiceSync.Outcome.NEEDS_REVIEW);
        verifyNoInteractions(previewBuilder, invoiceSyncService);
    }

    @Test
    void deliveryStillOnItsWayIsSyncedLikeAReceivedOne() {
        // given
        Delivery inTransit = receivedDeliveryWith("inv-1");
        inTransit.setReceivedAt(null);
        Invoice invoice = invoice("inv-1", false);
        InvoiceSyncPreview preview = preview(50.0);
        when(previewBuilder.build(STORE, DELIVERY, "inv-1")).thenReturn(preview);
        when(invoiceSyncService.apply(STORE, preview)).thenReturn(true);

        // when
        Optional<PerfectMatchInvoiceSync.Outcome> outcome = sync.syncAfterManualLink(STORE, DELIVERY, List.of(invoice));

        // then
        assertThat(outcome).contains(PerfectMatchInvoiceSync.Outcome.SYNCED);
    }

    @Test
    void deliverySyncedAlreadyIsOnlyLinked() {
        // given
        receivedDeliveryWith("inv-1").setSynced(true);

        // when
        Optional<PerfectMatchInvoiceSync.Outcome> outcome = sync.syncAfterManualLink(STORE, DELIVERY, List.of(invoice("inv-1", false)));

        // then
        assertThat(outcome).isEmpty();
        verifyNoInteractions(previewBuilder, invoiceSyncService);
    }

    @Test
    void linkThatFoundNothingChangesNothing() {
        // when
        Optional<PerfectMatchInvoiceSync.Outcome> outcome = sync.syncAfterManualLink(STORE, DELIVERY, List.of());

        // then
        assertThat(outcome).isEmpty();
        verifyNoInteractions(deliveriesRepository, previewBuilder, invoiceSyncService);
    }

    @Test
    void syncRefusedByTheInvoicingSystemLeavesTheInvoiceLinked() {
        // given
        receivedDeliveryWith("inv-1");
        InvoiceSyncPreview preview = preview(50.0);
        when(previewBuilder.build(STORE, DELIVERY, "inv-1")).thenReturn(preview);
        when(invoiceSyncService.apply(STORE, preview)).thenThrow(new IllegalStateException("invoicing system down"));

        // when
        Optional<PerfectMatchInvoiceSync.Outcome> outcome = sync.syncAfterManualLink(STORE, DELIVERY, List.of(invoice("inv-1", false)));

        // then
        assertThat(outcome).contains(PerfectMatchInvoiceSync.Outcome.NEEDS_REVIEW);
        verify(invoiceSyncService).apply(STORE, preview);
    }

    private Delivery receivedDeliveryWith(String invoiceId) {
        Delivery delivery = new Delivery(STORE, "ZK/1", "Acme");
        delivery.setDeliveryId(DELIVERY);
        delivery.setReceivedAt(LocalDateTime.of(2026, 12, 7, 10, 0));
        delivery.addDocument(new Document(invoiceId, "FV/" + invoiceId, null, DocumentType.InvoiceVat));
        when(deliveriesRepository.findById(STORE, DELIVERY)).thenReturn(delivery);
        return delivery;
    }

    private static Invoice invoice(String id, boolean paid) {
        return new Invoice(id, "FV/" + id, null, Price.fromNet(100.0), null, "PLN", 1.0, paid, null, List.of(), null, null);
    }

    private static InvoiceSyncPreview preview(double invoicePrice) {
        InvoiceSyncPreview.Mapping mapping = new InvoiceSyncPreview.Mapping();
        mapping.setEan("5901234123457");
        mapping.setUnitCost(50.0);
        mapping.setSelectedPositionId("pos-1");
        InvoiceSyncPreview.Option option = new InvoiceSyncPreview.Option();
        option.setId("pos-1");
        option.setQty(2);
        option.setPriceNet(invoicePrice);
        option.setTotalNet(invoicePrice * 2);
        InvoiceSyncPreview preview = new InvoiceSyncPreview();
        preview.setMappings(new ArrayList<>(List.of(mapping)));
        preview.setOptions(new ArrayList<>(List.of(option)));
        return preview;
    }
}
