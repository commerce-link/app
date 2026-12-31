package pl.commercelink.users;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import pl.commercelink.starter.security.UserRole;
import software.amazon.awssdk.services.cognitoidentityprovider.CognitoIdentityProviderClient;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminCreateUserRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminDeleteUserRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminGetUserRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminGetUserResponse;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminSetUserPasswordRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AttributeType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.DeliveryMediumType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.MessageActionType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.UserNotFoundException;

import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class CognitoUserService {

    private static final String STORE_ID_ATTRIBUTE = "custom:storeId";
    private static final String EMAIL_VERIFIED_ATTRIBUTE = "email_verified";

    private final CognitoIdentityProviderClient cognitoClient;

    @Value("${cognito.user-pool-id}")
    String userPoolId;

    public boolean userExists(String email) {
        try {
            cognitoClient.adminGetUser(AdminGetUserRequest.builder()
                    .userPoolId(userPoolId)
                    .username(email)
                    .build());
            return true;
        } catch (UserNotFoundException e) {
            return false;
        }
    }

    public void createStoreAdmin(String email, String storeId, String permanentPassword, boolean emailVerified) {
        cognitoClient.adminCreateUser(createUserRequest(email, storeId, emailVerified)
                .messageAction(MessageActionType.SUPPRESS)
                .build());
        cognitoClient.adminSetUserPassword(AdminSetUserPasswordRequest.builder()
                .userPoolId(userPoolId)
                .username(email)
                .password(permanentPassword)
                .permanent(true)
                .build());
    }

    public void deleteUser(String email) {
        try {
            cognitoClient.adminDeleteUser(AdminDeleteUserRequest.builder()
                    .userPoolId(userPoolId)
                    .username(email)
                    .build());
        } catch (UserNotFoundException ignored) {
        }
    }

    /**
     * Deletes the account only while it still points at the store. When two registrations of one e-mail race, the
     * loser rolls its own store back while the account belongs to the winner's store, which must keep it.
     */
    public void deleteStoreOwner(String email, String storeId) {
        if (findStoreOwner(email, storeId).isPresent()) {
            deleteUser(email);
        }
    }

    /** Like {@link #deleteStoreOwner}, but an account without the attribute counts as confirmed and stays. */
    public void deleteUnconfirmedStoreOwner(String email, String storeId) {
        boolean unconfirmed = findStoreOwner(email, storeId)
                .filter(owner -> hasAttribute(owner, EMAIL_VERIFIED_ATTRIBUTE, "false"))
                .isPresent();
        if (unconfirmed) {
            deleteUser(email);
        }
    }

    private Optional<AdminGetUserResponse> findStoreOwner(String email, String storeId) {
        AdminGetUserResponse user;
        try {
            user = cognitoClient.adminGetUser(AdminGetUserRequest.builder()
                    .userPoolId(userPoolId)
                    .username(email)
                    .build());
        } catch (UserNotFoundException e) {
            return Optional.empty();
        }
        if (!hasAttribute(user, STORE_ID_ATTRIBUTE, storeId)) {
            log.warn("The owner account of store {} belongs to another store, keeping it", storeId);
            return Optional.empty();
        }
        return Optional.of(user);
    }

    private static boolean hasAttribute(AdminGetUserResponse user, String name, String value) {
        return user.userAttributes().stream()
                .anyMatch(attribute -> name.equals(attribute.name()) && value.equals(attribute.value()));
    }

    private AdminCreateUserRequest.Builder createUserRequest(String email, String storeId, boolean emailVerified) {
        return AdminCreateUserRequest.builder()
                .userPoolId(userPoolId)
                .username(email)
                .desiredDeliveryMediums(DeliveryMediumType.EMAIL)
                .userAttributes(
                        AttributeType.builder().name("email").value(email).build(),
                        AttributeType.builder().name(EMAIL_VERIFIED_ATTRIBUTE).value(String.valueOf(emailVerified)).build(),
                        AttributeType.builder().name("name").value(email).build(),
                        AttributeType.builder().name("custom:role").value(UserRole.ADMIN.name()).build(),
                        AttributeType.builder().name(STORE_ID_ATTRIBUTE).value(storeId).build());
    }
}
