package pl.commercelink.registration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.ui.ExtendedModelMap;
import pl.commercelink.starter.security.model.CustomUser;
import pl.commercelink.stores.Store;
import pl.commercelink.stores.StoresRepository;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

@ExtendWith(MockitoExtension.class)
class TrialStartControllerTest {

    private static final String STORE_ID = "abc123def4";
    private static final String EMAIL = "anna@sklep.pl";
    private static final Locale POLISH = Locale.forLanguageTag("pl");

    @Mock private TrialStartService trialStartService;
    @Mock private StoresRepository storesRepository;

    private final ExtendedModelMap model = new ExtendedModelMap();
    private TrialStartController controller;

    @BeforeEach
    void setUp() {
        lenient().when(trialStartService.isAvailable()).thenReturn(true);
        controller = new TrialStartController(trialStartService, storesRepository, messages(),
                14, 14, "", "", "/dashboard");
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private static MessageSource messages() {
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        return messages;
    }

    private static void signedInAs(Map<String, String> customAttributes) {
        OidcIdToken idToken = new OidcIdToken("token", Instant.EPOCH, Instant.EPOCH.plusSeconds(3600),
                Map.of("sub", "user-1", "email", EMAIL));
        signedInAs(new DefaultOidcUser(List.of(), idToken), customAttributes);
    }

    private static void signedInAs(OAuth2User account, Map<String, String> customAttributes) {
        CustomUser user = new CustomUser(account, null, customAttributes);
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(user, null, List.of()));
    }

    private static void signedInAsAdmin() {
        signedInAs(Map.of("role", "ADMIN", "storeId", STORE_ID));
    }

    private String start(String storeName, String termsConsent) {
        return controller.start(storeName, termsConsent, model, POLISH);
    }

    private void verifyNothingStarted() {
        verify(trialStartService, never()).start(any(), any(), any());
    }

    @Test
    void adminWithoutStoreSeesTheForm() {
        // given
        signedInAsAdmin();

        // when
        String view = controller.trialPage(model);

        // then
        assertEquals("trial-start", view);
        assertEquals(true, model.getAttribute("canStart"));
        assertEquals(14, model.getAttribute("trialDays"));
        assertEquals(60, model.getAttribute("storeNameMaxLength"));
    }

    @Test
    void accountWithAStoreGoesToThePanel() {
        // given
        signedInAsAdmin();
        when(storesRepository.findByIdConsistently(STORE_ID)).thenReturn(new Store());

        // when / then
        assertEquals("redirect:/dashboard", controller.trialPage(model));
    }

    @Test
    void superAdminAndAccountWithoutANumberGoToThePanel() {
        // given
        signedInAs(Map.of("role", "SUPER_ADMIN", "storeId", STORE_ID));

        // when / then
        assertEquals("redirect:/dashboard", controller.trialPage(model));
        assertEquals("redirect:/dashboard", start("Mój sklep", "on"));

        // given
        signedInAs(Map.of("role", "ADMIN"));

        // when / then
        assertEquals("redirect:/dashboard", controller.trialPage(model));
        assertEquals("redirect:/dashboard", start("Mój sklep", "on"));
        verifyNothingStarted();
    }

    @Test
    void startsTheTrialAndOpensThePanel() {
        // given
        signedInAsAdmin();

        // when
        String view = start("Mój sklep", "on");

        // then
        assertEquals("redirect:/dashboard", view);
        verify(trialStartService).start(STORE_ID, EMAIL, "Mój sklep");
    }

    @Test
    void submittedFormReachesTheServiceAndOpensThePanel() throws Exception {
        // given
        signedInAsAdmin();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();

        // when / then
        mvc.perform(post("/dashboard/trial").param("storeName", "Mój sklep").param("termsConsent", "on"))
                .andExpect(redirectedUrl("/dashboard"));
        verify(trialStartService).start(STORE_ID, EMAIL, "Mój sklep");
    }

    @Test
    void startsTheTrialForAnAccountSignedInOnTheHostedPage() {
        // given: unlike the sign-in right after registration, the hosted page gives an account without OIDC claims
        signedInAs(new DefaultOAuth2User(List.of(), Map.of("email", EMAIL), "email"),
                Map.of("role", "ADMIN", "storeId", STORE_ID));

        // when
        start("Mój sklep", "on");

        // then
        verify(trialStartService).start(STORE_ID, EMAIL, "Mój sklep");
    }

    @Test
    void requiresTheTerms() {
        // given
        signedInAsAdmin();

        // when
        String view = start("Mój sklep", null);

        // then
        assertEquals("trial-start", view);
        assertEquals(Map.of("termsConsent", "trial.error.terms-consent-required"), model.getAttribute("fieldErrors"));
        assertEquals("termsConsent", model.getAttribute("autofocus"));
        assertEquals("Mój sklep", model.getAttribute("storeName"));
        verifyNothingStarted();
    }

    @Test
    void badNameStandsUnderItsField() {
        // given
        signedInAsAdmin();
        doThrow(new RegistrationException(RegistrationException.Reason.INVALID_STORE_NAME))
                .when(trialStartService).start(STORE_ID, EMAIL, "S");

        // when
        String view = start("S", "on");

        // then
        assertEquals("trial-start", view);
        assertEquals(Map.of("storeName", "registration.error.invalid-store-name"), model.getAttribute("fieldErrors"));
        assertEquals("S", model.getAttribute("storeName"));
        assertEquals(true, model.getAttribute("termsConsent"));
        assertNull(model.getAttribute("errorMessage"));
    }

    @Test
    void failedStartIsAnAlertAndKeepsTheForm() {
        // given
        signedInAsAdmin();
        doThrow(new RegistrationException(RegistrationException.Reason.CREATION_FAILED))
                .when(trialStartService).start(STORE_ID, EMAIL, "Mój sklep");

        // when
        String view = start("Mój sklep", "on");

        // then
        assertEquals("trial-start", view);
        assertEquals("Nie udało się utworzyć sklepu. Spróbuj ponownie za chwilę.", model.getAttribute("errorMessage"));
        assertEquals(true, model.getAttribute("canStart"));
        assertEquals("Mój sklep", model.getAttribute("storeName"));
    }

    @Test
    void userRoleCannotStart() {
        // given
        signedInAs(Map.of("role", "USER", "storeId", STORE_ID));

        // when
        String page = controller.trialPage(model);
        String submit = start("Mój sklep", "on");

        // then
        assertEquals("trial-start", page);
        assertEquals(false, model.getAttribute("canStart"));
        assertEquals("redirect:/dashboard/trial", submit);
        verifyNothingStarted();
    }

    @Test
    void nothingStartsWhenItIsNotAvailable() {
        // given
        signedInAsAdmin();
        when(trialStartService.isAvailable()).thenReturn(false);

        // when
        String page = controller.trialPage(model);
        String submit = start("Mój sklep", "on");

        // then
        assertEquals("trial-start", page);
        assertEquals(false, model.getAttribute("canStart"));
        assertEquals("redirect:/dashboard/trial", submit);
        verifyNothingStarted();
    }
}
