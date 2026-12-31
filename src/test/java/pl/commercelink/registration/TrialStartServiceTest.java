package pl.commercelink.registration;

import com.amazonaws.services.dynamodbv2.model.ConditionalCheckFailedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pl.commercelink.stores.CreateStoreRequest;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoreCreationService;
import pl.commercelink.stores.StoresRepository;
import pl.commercelink.stores.TrialPeriod;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TrialStartServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-08T10:00:00Z");
    private static final String STORE_ID = "abc123def4";
    private static final String EMAIL = "anna@sklep.pl";

    @Mock private StoresRepository storesRepository;
    @Mock private StoreCreationService storeCreationService;

    private TrialStartService service(boolean enabled, boolean demo) {
        return new TrialStartService(storesRepository, storeCreationService, Clock.fixed(NOW, ZoneOffset.UTC),
                enabled, demo, 14);
    }

    private RegistrationException.Reason reasonFor(String storeName) {
        return assertThrows(RegistrationException.class,
                () -> service(true, false).start(STORE_ID, EMAIL, storeName)).getReason();
    }

    @Test
    void startsATrialStoreUnderTheNumberOfTheAccount() {
        // when
        service(true, false).start(STORE_ID, EMAIL, "  Mój sklep ");

        // then
        verify(storeCreationService).createStore(
                CreateStoreRequest.registered(STORE_ID, "Mój sklep", TrialPeriod.starting(EMAIL, NOW, 14)));
    }

    @Test
    void leavesAnExistingStoreAlone() {
        // given
        when(storesRepository.findByIdConsistently(STORE_ID)).thenReturn(new Store());

        // when
        service(true, false).start(STORE_ID, EMAIL, "Mój sklep");

        // then
        verifyNoInteractions(storeCreationService);
    }

    @Test
    void secondClickAtTheSameMomentFindsTheStoreOfTheFirst() {
        // given
        when(storesRepository.findByIdConsistently(STORE_ID)).thenReturn(null, new Store());
        when(storeCreationService.createStore(any())).thenThrow(new ConditionalCheckFailedException("version"));

        // when / then
        assertDoesNotThrow(() -> service(true, false).start(STORE_ID, EMAIL, "Mój sklep"));
    }

    @Test
    void refusedSaveWithoutAStoreIsReported() {
        // given
        when(storeCreationService.createStore(any())).thenThrow(new ConditionalCheckFailedException("version"));

        // when / then
        assertEquals(RegistrationException.Reason.CREATION_FAILED, reasonFor("Mój sklep"));
    }

    @Test
    void failedSaveIsReported() {
        // given
        when(storeCreationService.createStore(any())).thenThrow(new RuntimeException("dynamo down"));

        // when / then
        assertEquals(RegistrationException.Reason.CREATION_FAILED, reasonFor("Mój sklep"));
    }

    @Test
    void refusesABadNameBeforeTouchingTheStore() {
        // when / then
        assertEquals(RegistrationException.Reason.STORE_NAME_REQUIRED, reasonFor("  "));
        assertEquals(RegistrationException.Reason.INVALID_STORE_NAME, reasonFor("x"));
        assertEquals(RegistrationException.Reason.INVALID_STORE_NAME, reasonFor("x".repeat(61)));
        verifyNoInteractions(storesRepository, storeCreationService);
    }

    @Test
    void isAvailableOnlyWithRegistrationOnAndOutsideDemo() {
        // when / then
        assertTrue(service(true, false).isAvailable());
        assertFalse(service(false, false).isAvailable());
        assertFalse(service(true, true).isAvailable());
        assertThrows(IllegalStateException.class, () -> service(false, false).start(STORE_ID, EMAIL, "Mój sklep"));
    }
}
