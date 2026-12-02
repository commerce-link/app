package pl.commercelink.inventory.deliveries;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pl.commercelink.documents.Document;
import pl.commercelink.documents.DocumentType;
import pl.commercelink.invoicing.InvoicingProviderFactory;
import pl.commercelink.invoicing.api.Invoice;
import pl.commercelink.invoicing.api.Price;
import pl.commercelink.stores.StoresRepository;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InvoiceLinkingServiceTest {

    private static final String STORE = "store-1";

    @Mock
    private StoresRepository storesRepository;
    @Mock
    private InvoicingProviderFactory invoicingProviderFactory;
    @Mock
    private DeliveriesRepository deliveriesRepository;

    @InjectMocks
    private InvoiceLinkingService service;

    @Test
    void invoiceIsLinkedToTheDelivery() {
        // given
        Delivery delivery = new Delivery(STORE, "ZK/1", "Acme");
        when(deliveriesRepository.findById(STORE, delivery.getDeliveryId())).thenReturn(delivery);

        // when
        service.linkInvoice(STORE, delivery.getDeliveryId(), invoice("inv-1"));

        // then
        assertThat(delivery.getDocuments()).extracting(Document::getId).containsExactly("inv-1");
        assertThat(delivery.isInvoiced()).isTrue();
        verify(deliveriesRepository).save(delivery);
    }

    @Test
    void invoiceAlreadyLinkedIsNotLinkedAgain() {
        // given
        Delivery delivery = new Delivery(STORE, "ZK/1", "Acme");
        delivery.addDocument(new Document("inv-1", "FV/inv-1", null, DocumentType.InvoiceVat));
        when(deliveriesRepository.findById(STORE, delivery.getDeliveryId())).thenReturn(delivery);

        // when
        service.linkInvoice(STORE, delivery.getDeliveryId(), invoice("inv-1"));

        // then
        assertThat(delivery.getDocuments()).hasSize(1);
        verify(deliveriesRepository, never()).save(any());
    }

    private static Invoice invoice(String id) {
        return new Invoice(id, "FV/" + id, null, Price.fromNet(100.0), null, "PLN", 1.0, false, null, List.of(), null, null);
    }
}
