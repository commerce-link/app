package pl.commercelink.registration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import pl.commercelink.starter.security.CustomSecurityContext;
import pl.commercelink.starter.security.UserRole;
import pl.commercelink.stores.StoresRepository;

import java.util.Locale;
import java.util.Set;

/**
 * The page an account without a store gets instead of the dashboard: its admin starts a trial store there. It stays
 * under /dashboard, because only those paths are covered by the CSRF check and ask for a confirmed e-mail.
 */
@Controller
public class TrialStartController {

    public static final String PATH = "/dashboard/trial";

    private static final String VIEW = "trial-start";
    private static final Set<String> FIELDS = Set.of("storeName", "termsConsent");

    private final TrialStartService trialStartService;
    private final StoresRepository storesRepository;
    private final MessageSource messageSource;
    private final int trialDays;
    private final int trialRetentionDays;
    private final String termsUrl;
    private final String contactEmail;
    private final String homeUrl;

    public TrialStartController(TrialStartService trialStartService,
                                StoresRepository storesRepository,
                                MessageSource messageSource,
                                @Value("${app.registration.trial-days}") int trialDays,
                                @Value("${app.registration.trial-retention-days}") int trialRetentionDays,
                                @Value("${app.terms-url:}") String termsUrl,
                                @Value("${app.registration.trial-contact-email:}") String contactEmail,
                                @Value("${application.home}") String homeUrl) {
        this.trialStartService = trialStartService;
        this.storesRepository = storesRepository;
        this.messageSource = messageSource;
        this.trialDays = trialDays;
        this.trialRetentionDays = trialRetentionDays;
        this.termsUrl = termsUrl;
        this.contactEmail = contactEmail;
        this.homeUrl = homeUrl;
    }

    @GetMapping(PATH)
    public String trialPage(Model model) {
        if (!isStoreMissing()) {
            return "redirect:" + homeUrl;
        }
        addPageAttributes(model);
        return VIEW;
    }

    @PostMapping(PATH)
    public String start(@RequestParam(required = false) String storeName,
                        @RequestParam(required = false) String termsConsent,
                        Model model,
                        Locale locale) {
        if (!isStoreMissing()) {
            return "redirect:" + homeUrl;
        }
        if (!canStart()) {
            return "redirect:" + PATH;
        }
        addPageAttributes(model);
        model.addAttribute("storeName", storeName);
        model.addAttribute("termsConsent", termsConsent != null);

        if (termsConsent == null) {
            return reject(model, "trial.error.terms-consent-required", locale);
        }
        try {
            trialStartService.start(CustomSecurityContext.getStoreId(), ownerEmail(), storeName);
            return "redirect:" + homeUrl;
        } catch (RegistrationException e) {
            return reject(model, messageKey(e), locale);
        }
    }

    /**
     * Never true for a super admin and an account without a number, whom the dashboard lets in without a store. The read
     * is consistent like the one that sent the account here, so the two cannot disagree and redirect in a loop.
     */
    private boolean isStoreMissing() {
        String storeId = CustomSecurityContext.getStoreId();
        return storeId != null
                && !CustomSecurityContext.hasRole(UserRole.SUPER_ADMIN.name())
                && storesRepository.findByIdConsistently(storeId) == null;
    }

    private boolean canStart() {
        return isStoreAdmin() && trialStartService.isAvailable();
    }

    private static boolean isStoreAdmin() {
        return CustomSecurityContext.hasRole(UserRole.ADMIN.name());
    }

    // Read as a plain attribute: CustomUser.getEmail() needs OIDC claims, which an account signed in on the hosted
    // page does not have.
    private static String ownerEmail() {
        return CustomSecurityContext.getLoggedInUser()
                .map(user -> (String) user.getAttribute("email"))
                .orElse(null);
    }

    // The shared text of a failed creation speaks of the account, which exists here; only the store is missing.
    private static String messageKey(RegistrationException e) {
        return e.getReason() == RegistrationException.Reason.CREATION_FAILED
                ? "trial.error.creation-failed"
                : e.messageKey();
    }

    private String reject(Model model, String messageKey, Locale locale) {
        RegistrationErrors.reject(model, messageKey, FIELDS, messageSource, locale);
        return VIEW;
    }

    private void addPageAttributes(Model model) {
        RegistrationErrors.prepare(model, "storeName");
        model.addAttribute("canStart", canStart());
        model.addAttribute("storeAdmin", isStoreAdmin());
        model.addAttribute("storeNameMaxLength", StoreNames.MAX);
        model.addAttribute("trialDays", trialDays);
        model.addAttribute("trialRetentionDays", trialRetentionDays);
        model.addAttribute("termsUrl", termsUrl.isBlank() ? null : termsUrl);
        model.addAttribute("contactEmail", contactEmail.isBlank() ? null : contactEmail);
    }
}
