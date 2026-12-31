package pl.commercelink.registration;

import com.amazonaws.services.dynamodbv2.model.ConditionalCheckFailedException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import pl.commercelink.stores.CreateStoreRequest;
import pl.commercelink.stores.StoreCreationService;
import pl.commercelink.stores.StoresRepository;
import pl.commercelink.stores.TrialPeriod;

import java.time.Clock;

/** Starts a trial store under the number a signed-in account already has, when no store exists under it. */
@Slf4j
@Service
public class TrialStartService {

    private final StoresRepository storesRepository;
    private final StoreCreationService storeCreationService;
    private final Clock clock;
    private final boolean registrationEnabled;
    private final boolean demoMode;
    private final int trialDays;

    @Autowired
    public TrialStartService(StoresRepository storesRepository,
                             StoreCreationService storeCreationService,
                             @Value("${app.registration.enabled:false}") boolean registrationEnabled,
                             @Value("${app.registration.demo:false}") boolean demoMode,
                             @Value("${app.registration.trial-days}") int trialDays) {
        this(storesRepository, storeCreationService, Clock.systemUTC(), registrationEnabled, demoMode, trialDays);
    }

    TrialStartService(StoresRepository storesRepository,
                      StoreCreationService storeCreationService,
                      Clock clock,
                      boolean registrationEnabled,
                      boolean demoMode,
                      int trialDays) {
        this.storesRepository = storesRepository;
        this.storeCreationService = storeCreationService;
        this.clock = clock;
        this.registrationEnabled = registrationEnabled;
        this.demoMode = demoMode;
        this.trialDays = trialDays;
    }

    public boolean isAvailable() {
        return registrationEnabled && !demoMode;
    }

    public void start(String storeId, String ownerEmail, String storeName) {
        if (!isAvailable()) {
            throw new IllegalStateException("Starting a trial is not available");
        }
        String name = StoreNames.validated(storeName);
        if (storesRepository.findByIdConsistently(storeId) != null) {
            return;
        }
        TrialPeriod trial = TrialPeriod.starting(ownerEmail, clock.instant(), trialDays);
        try {
            storeCreationService.createStore(CreateStoreRequest.registered(storeId, name, trial));
        } catch (ConditionalCheckFailedException e) {
            // two requests at once: Store is versioned, so the other one saved it first
            if (storesRepository.findByIdConsistently(storeId) == null) {
                throw creationFailed(storeId, e);
            }
        } catch (RuntimeException e) {
            throw creationFailed(storeId, e);
        }
    }

    private static RegistrationException creationFailed(String storeId, RuntimeException cause) {
        log.error("Creation of trial store {} failed", storeId, cause);
        return new RegistrationException(RegistrationException.Reason.CREATION_FAILED);
    }
}
