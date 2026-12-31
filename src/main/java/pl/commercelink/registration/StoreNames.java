package pl.commercelink.registration;

final class StoreNames {

    private static final int MIN = 2;
    static final int MAX = 60;

    private StoreNames() {
    }

    static String validated(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            throw new RegistrationException(RegistrationException.Reason.STORE_NAME_REQUIRED);
        }
        if (trimmed.length() < MIN || trimmed.length() > MAX) {
            throw new RegistrationException(RegistrationException.Reason.INVALID_STORE_NAME);
        }
        return trimmed;
    }
}
