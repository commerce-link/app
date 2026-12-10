package pl.commercelink.stores;

import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBAttribute;
import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBHashKey;
import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBIgnore;
import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBTable;
import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBVersionAttribute;
import lombok.Getter;
import lombok.Setter;
import pl.commercelink.orders.BillingDetails;
import pl.commercelink.orders.ShipmentType;
import pl.commercelink.orders.ShippingDetails;
import pl.commercelink.orders.notifications.EmailNotificationType;
import pl.commercelink.orders.fulfilment.FulfilmentType;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.apache.commons.lang3.StringUtils.isBlank;

@DynamoDBTable(tableName = "Stores")
public class Store {

    @DynamoDBHashKey(attributeName = "storeId")
    private String storeId;
    @DynamoDBAttribute(attributeName = "name")
    private String name;
    @DynamoDBAttribute(attributeName = "branding")
    private Branding branding;
    @DynamoDBAttribute(attributeName = "invoicing")
    private InvoicingConfiguration invoicingConfiguration;
    @DynamoDBAttribute(attributeName = "receipts")
    private ReceiptConfiguration receiptConfiguration;
    @DynamoDBAttribute(attributeName = "marketplaces")
    private List<MarketplaceIntegration> marketplaces = new LinkedList<>();
    @DynamoDBAttribute(attributeName = "payments")
    private List<PaymentIntegration> payments = new LinkedList<>();
    @DynamoDBAttribute(attributeName = "bankAccounts")
    private List<BankAccount> bankAccounts = new LinkedList<>();
    @DynamoDBAttribute(attributeName = "clientNotifications")
    private ClientNotificationsConfiguration clientNotificationsConfiguration;
    @DynamoDBAttribute(attributeName = "integrations")
    private List<Integration> integrations = new LinkedList<>();
    @DynamoDBAttribute(attributeName = "apiKey")
    private String apiKey;
    @DynamoDBAttribute(attributeName = "fulfilment")
    private FulfilmentConfiguration fulfilmentConfiguration;
    @DynamoDBAttribute(attributeName = "billingDetails")
    private BillingDetails billingDetails;
    @DynamoDBAttribute(attributeName = "shippingDetails")
    private List<ShippingDetails> shippingDetails = new LinkedList<>();
    @DynamoDBAttribute(attributeName = "checkout")
    private CheckoutConfiguration checkoutConfiguration;
    @DynamoDBAttribute(attributeName = "rma")
    private RMAConfiguration rmaConfiguration;
    @DynamoDBAttribute(attributeName = "warehouse")
    private WarehouseConfiguration warehouseConfiguration;
    @DynamoDBAttribute(attributeName = "reporting")
    private ReportingConfiguration reportingConfiguration;
    @DynamoDBAttribute(attributeName = "shipping")
    private ShippingConfiguration shippingConfiguration;
    @DynamoDBAttribute(attributeName = "demo")
    private DemoStoreMetadata demo;
    @DynamoDBAttribute(attributeName = "trial")
    @Getter
    @Setter
    private TrialPeriod trial;
    // No value means active: the stores created before the flag existed never got one.
    @DynamoDBAttribute(attributeName = "active")
    @Getter
    @Setter
    private Boolean active;
    @DynamoDBAttribute(attributeName = "deactivation")
    @Getter
    @Setter
    private StoreDeactivation deactivation;
    @DynamoDBAttribute(attributeName = "createdAt")
    private String createdAt;
    @DynamoDBVersionAttribute
    private Long version;

    public Store() {
    }

    @DynamoDBIgnore
    public MarketplaceIntegration getMarketplaceIntegration(String marketplaceName) {
        Optional<MarketplaceIntegration> integration = marketplaces.stream()
                .filter(i -> marketplaceName.equals(i.getName()))
                .findFirst();
        return integration.orElse(null);
    }

    @DynamoDBIgnore
    public void updateLastFetchedAt(String marketplaceName) {
        marketplaces.forEach(marketplace -> {
            if (marketplaceName.equals(marketplace.getName())) {
                marketplace.setLastFetchedAt(LocalDateTime.now());
            }
        });
    }

    @DynamoDBIgnore
    public void markConnectionAsRestored(String marketplace) {
        marketplaces.forEach(m -> {
            if (marketplace.equals(m.getName())) {
                m.setLoggedIn(true);
            }
        });
    }

    @DynamoDBIgnore
    public void markConnectionAsLost(String marketplace) {
        marketplaces.forEach(m -> {
            if (marketplace.equals(m.getName())) {
                m.setLoggedIn(false);
            }
        });
    }

    @DynamoDBIgnore
    public ShippingDetails getDefaultShippingDetails() {
        return shippingDetails.stream()
                .filter(ShippingDetails::is_default)
                .findFirst()
                .orElse(null);
    }

    @DynamoDBIgnore
    public Optional<ShippingDetails> findShippingDetails(String id) {
        return shippingDetails.stream().filter(details -> id.equals(details.getId())).findFirst();
    }

    @DynamoDBIgnore
    public void addShippingDetails(ShippingDetails details, boolean makeDefault) {
        if (isBlank(details.getId())) {
            details.setId(UUID.randomUUID().toString());
        }
        boolean becomesDefault = makeDefault || shippingDetails.stream().noneMatch(ShippingDetails::is_default);
        if (becomesDefault) {
            shippingDetails.forEach(other -> other.set_default(false));
        }
        details.set_default(becomesDefault);
        shippingDetails.add(details);
    }

    @DynamoDBIgnore
    public boolean makeDefaultShippingDetails(String id) {
        if (findShippingDetails(id).isEmpty()) {
            return false;
        }
        shippingDetails.forEach(details -> details.set_default(id.equals(details.getId())));
        return true;
    }

    @DynamoDBIgnore
    public boolean removeShippingDetails(String id) {
        boolean removed = shippingDetails.removeIf(details -> id.equals(details.getId()));
        if (removed && !shippingDetails.isEmpty() && shippingDetails.stream().noneMatch(ShippingDetails::is_default)) {
            shippingDetails.getFirst().set_default(true);
        }
        return removed;
    }

    @DynamoDBIgnore
    public boolean assignMissingShippingDetailsIds() {
        boolean changed = false;
        for (ShippingDetails details : shippingDetails) {
            if (isBlank(details.getId())) {
                details.setId(UUID.randomUUID().toString());
                changed = true;
            }
        }
        return changed;
    }

    @DynamoDBIgnore
    public BankAccount getDefaultBankAccount() {
        return bankAccounts.stream()
                .filter(BankAccount::is_default)
                .findFirst()
                .orElse(null);
    }

    @DynamoDBIgnore
    public Optional<BankAccount> findBankAccount(String id) {
        return bankAccounts.stream().filter(account -> id != null && id.equals(account.getId())).findFirst();
    }

    /** The first account becomes the default: only the default one is read (offer transfer details, cash on delivery). */
    @DynamoDBIgnore
    public void addBankAccount(BankAccount account, boolean makeDefault) {
        if (isBlank(account.getId())) {
            account.setId(UUID.randomUUID().toString());
        }
        boolean becomesDefault = makeDefault || bankAccounts.stream().noneMatch(BankAccount::is_default);
        if (becomesDefault) {
            bankAccounts.forEach(other -> other.set_default(false));
        }
        account.set_default(becomesDefault);
        bankAccounts.add(account);
    }

    @DynamoDBIgnore
    public boolean makeDefaultBankAccount(String id) {
        if (findBankAccount(id).isEmpty()) {
            return false;
        }
        bankAccounts.forEach(account -> account.set_default(id.equals(account.getId())));
        return true;
    }

    @DynamoDBIgnore
    public boolean removeBankAccount(String id) {
        boolean removed = bankAccounts.removeIf(account -> id.equals(account.getId()));
        if (removed && !bankAccounts.isEmpty() && bankAccounts.stream().noneMatch(BankAccount::is_default)) {
            bankAccounts.getFirst().set_default(true);
        }
        return removed;
    }

    /**
     * The name configured for the integration type, or null. A provider that lost its authorisation is stored with a
     * null name (ShippingProviderFactory#onAuthorizationLost) and reads as not configured: findFirst on a null element
     * would throw, taking down every page that asks (the order page, the courier page).
     */
    @DynamoDBIgnore
    public String getConfigurationValue(IntegrationType type) {
        return integrations.stream()
                .filter(config -> config.getType() == type)
                .map(Integration::getName)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    @DynamoDBIgnore
    public void removeIntegration(IntegrationType type) {
        integrations.removeIf(config -> config.getType() == type);
    }

    /** The integration the store-wide shipping settings belong to (carrier dictionary, carriers, webhook), or null. */
    @DynamoDBIgnore
    public String defaultShippingIntegration() {
        return getConfigurationValue(IntegrationType.SHIPPING_PROVIDER);
    }

    /** The shipping integrations next to the default one (ShippingConfiguration#additionalIntegrations). */
    @DynamoDBIgnore
    public List<String> additionalShippingIntegrations() {
        if (shippingConfiguration == null || shippingConfiguration.getAdditionalIntegrations() == null) {
            return List.of();
        }
        return shippingConfiguration.getAdditionalIntegrations().stream()
                .filter(Objects::nonNull)
                .distinct()
                .toList();
    }

    /** Adds an additional shipping integration once; a store without shipping settings gets them. */
    @DynamoDBIgnore
    public void addAdditionalShippingIntegration(String name) {
        if (name == null || additionalShippingIntegrations().contains(name)) {
            return;
        }
        if (shippingConfiguration == null) {
            shippingConfiguration = new ShippingConfiguration();
        }
        if (shippingConfiguration.getAdditionalIntegrations() == null) {
            shippingConfiguration.setAdditionalIntegrations(new LinkedList<>());
        }
        shippingConfiguration.getAdditionalIntegrations().add(name);
    }

    @DynamoDBIgnore
    public void removeAdditionalShippingIntegration(String name) {
        if (shippingConfiguration != null && shippingConfiguration.getAdditionalIntegrations() != null) {
            shippingConfiguration.getAdditionalIntegrations().removeIf(existing -> Objects.equals(existing, name));
        }
    }

    /** The default integration first, then the additional ones; a lost default (null name) is left out. */
    @DynamoDBIgnore
    public List<String> shippingIntegrationNames() {
        List<String> names = new ArrayList<>();
        String defaultName = defaultShippingIntegration();
        if (defaultName != null) {
            names.add(defaultName);
        }
        additionalShippingIntegrations().stream()
                .filter(name -> !names.contains(name))
                .forEach(names::add);
        return List.copyOf(names);
    }

    @DynamoDBIgnore
    public boolean hasShippingIntegration(String name) {
        return name != null && shippingIntegrationNames().contains(name);
    }

    @DynamoDBIgnore
    public void removeMarketplaceIntegration(String marketplaceName) {
        marketplaces.removeIf(m -> marketplaceName.equals(m.getName()));
    }

    @DynamoDBIgnore
    public Optional<PaymentIntegration> getDefaultPaymentIntegration() {
        return payments.stream().filter(PaymentIntegration::is_default).findFirst();
    }

    @DynamoDBIgnore
    public PaymentIntegration getPaymentIntegration(String paymentName) {
        return payments.stream()
                .filter(p -> paymentName.equals(p.getName()))
                .findFirst()
                .orElse(null);
    }

    @DynamoDBIgnore
    public PaymentIntegration getPaymentIntegrationOrDefault(String paymentOptionId) {
        if (isBlank(paymentOptionId)) {
            return getDefaultPaymentIntegration()
                    .orElseThrow(() -> new IllegalStateException("No default payment provider configured for store: " + storeId));
        }
        PaymentIntegration integration = getPaymentIntegration(paymentOptionId);
        if (integration == null) {
            throw new IllegalStateException("Payment integration not found: " + paymentOptionId);
        }
        return integration;
    }

    @DynamoDBIgnore
    public void addPaymentIntegration(String paymentName) {
        if (getPaymentIntegration(paymentName) != null) {
            return;
        }
        boolean isFirst = payments.isEmpty();
        payments.add(new PaymentIntegration(paymentName, isFirst));
    }

    @DynamoDBIgnore
    public void setDefaultPaymentIntegration(String paymentName) {
        payments.forEach(p -> p.set_default(paymentName.equals(p.getName())));
    }

    @DynamoDBIgnore
    public void removePaymentIntegration(String paymentName) {
        boolean wasDefault = payments.stream()
                .anyMatch(p -> paymentName.equals(p.getName()) && p.is_default());
        payments.removeIf(p -> paymentName.equals(p.getName()));
        if (wasDefault && !payments.isEmpty()) {
            payments.get(0).set_default(true);
        }
    }

    @DynamoDBIgnore
    public void setConfigurationValue(IntegrationType type, String value) {
        integrations.removeIf(config -> config.getType() == type);
        integrations.add(new Integration(type, value));
    }

    @DynamoDBIgnore
    public String getSecretesName(IntegrationType integrationType){
        return getStoreId() + "-" + getConfigurationValue(integrationType);
    }

    @DynamoDBIgnore
    public String getSecretesName(String integrationName){
        return getStoreId() + "-" + integrationName.toLowerCase();
    }

    @DynamoDBIgnore
    public boolean hasIntegration(IntegrationType integrationType) {
        return integrations.stream().anyMatch(integration -> integration.getType() == integrationType);
    }

    @DynamoDBIgnore
    public boolean hasActiveMarketplaceIntegration(String marketplace) {
        return marketplaces.stream().anyMatch(integration -> marketplace.equals(integration.getName()) && integration.isLoggedIn());
    }

    @DynamoDBIgnore
    public MarketplaceIntegration connectMarketplace(String marketplace, boolean requiresDeviceAuth) {
        MarketplaceIntegration integration = getMarketplaceIntegration(marketplace);
        if (integration == null) {
            integration = new MarketplaceIntegration(marketplace);
            integration.setLoggedIn(!requiresDeviceAuth);
            marketplaces.add(integration);
        } else if (!requiresDeviceAuth) {
            markConnectionAsRestored(marketplace);
        }
        return integration;
    }

    @DynamoDBIgnore
    public boolean hasDocumentsGenerationEnabled() {
        return warehouseConfiguration != null && warehouseConfiguration.isDocumentsGenerationEnabled();
    }

    public String getStoreId() {
        return storeId;
    }

    public void setStoreId(String storeId) {
        this.storeId = storeId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Long getVersion() {
        return version;
    }

    public void setVersion(Long version) {
        this.version = version;
    }

    public List<MarketplaceIntegration> getMarketplaces() {
        return marketplaces;
    }

    public void setMarketplaces(List<MarketplaceIntegration> marketplaces) {
        this.marketplaces = marketplaces;
    }

    public List<PaymentIntegration> getPayments() {
        return payments;
    }

    public void setPayments(List<PaymentIntegration> payments) {
        this.payments = payments;
    }

    public Branding getBranding() { return branding; }
    
    public void setBranding(Branding branding) { this.branding = branding; }

    public List<BankAccount> getBankAccounts() { return bankAccounts; }

    public void setBankAccounts(List<BankAccount> bankAccounts) { this.bankAccounts = bankAccounts; }

    public InvoicingConfiguration getInvoicingConfiguration() {
        return invoicingConfiguration;
    }

    public void setInvoicingConfiguration(InvoicingConfiguration invoicingConfiguration) {
        this.invoicingConfiguration = invoicingConfiguration;
    }

    public ReceiptConfiguration getReceiptConfiguration() {
        if (receiptConfiguration == null) {
            receiptConfiguration = new ReceiptConfiguration();
        }
        return receiptConfiguration;
    }

    public void setReceiptConfiguration(ReceiptConfiguration receiptConfiguration) {
        this.receiptConfiguration = receiptConfiguration;
    }

    public ClientNotificationsConfiguration getClientNotificationsConfiguration() {
        return clientNotificationsConfiguration;
    }

    public void setClientNotificationsConfiguration(ClientNotificationsConfiguration clientNotificationsConfiguration) {
        this.clientNotificationsConfiguration = clientNotificationsConfiguration;
    }

    public List<Integration> getIntegrations() {
        return integrations;
    }

    public void setIntegrations(List<Integration> integrations) {
        this.integrations = integrations;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public FulfilmentConfiguration getFulfilmentConfiguration() {
        return fulfilmentConfiguration;
    }

    public void setFulfilmentConfiguration(FulfilmentConfiguration fulfilmentConfiguration) {
        this.fulfilmentConfiguration = fulfilmentConfiguration;
    }

    public BillingDetails getBillingDetails() {
        return billingDetails;
    }

    public void setBillingDetails(BillingDetails billingDetails) {
        this.billingDetails = billingDetails;
    }

    public List<ShippingDetails> getShippingDetails() {
        return shippingDetails;
    }

    public void setShippingDetails(List<ShippingDetails> shippingDetails) {
        this.shippingDetails = shippingDetails;
    }

    public CheckoutConfiguration getCheckoutConfiguration() {
        return checkoutConfiguration;
    }

    public void setCheckoutConfiguration(CheckoutConfiguration checkoutConfiguration) {
        this.checkoutConfiguration = checkoutConfiguration;
    }

    public RMAConfiguration getRmaConfiguration() {
        return rmaConfiguration;
    }

    public void setRmaConfiguration(RMAConfiguration rmaConfiguration) {
        this.rmaConfiguration = rmaConfiguration;
    }

    public WarehouseConfiguration getWarehouseConfiguration() {
        return warehouseConfiguration;
    }

    public void setWarehouseConfiguration(WarehouseConfiguration warehouseConfiguration) {
        this.warehouseConfiguration = warehouseConfiguration;
    }

    public ReportingConfiguration getReportingConfiguration() {
        return reportingConfiguration;
    }

    public void setReportingConfiguration(ReportingConfiguration reportingConfiguration) {
        this.reportingConfiguration = reportingConfiguration;
    }

    public ShippingConfiguration getShippingConfiguration() {
        return shippingConfiguration;
    }

    public void setShippingConfiguration(ShippingConfiguration shippingConfiguration) {
        this.shippingConfiguration = shippingConfiguration;
    }

    public DemoStoreMetadata getDemo() {
        return demo;
    }

    public void setDemo(DemoStoreMetadata demo) {
        this.demo = demo;
    }

    public String getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(String createdAt) {
        this.createdAt = createdAt;
    }

    @DynamoDBIgnore
    public boolean isDemoExpired(Instant now) {
        return demo != null && demo.getExpiresAt() != null && Instant.parse(demo.getExpiresAt()).isBefore(now);
    }

    /** A trial store stops being active the moment its trial ends, before anything marks it as deactivated. */
    @DynamoDBIgnore
    public boolean isActive(Instant now) {
        return !Boolean.FALSE.equals(active) && !isTrialExpired(now);
    }

    @DynamoDBIgnore
    public boolean isTrialExpired(Instant now) {
        return trial != null && trial.isExpired(now);
    }

    @DynamoDBIgnore
    public boolean isGoogleAdsConversionsEnabled(String token) {
        if (reportingConfiguration == null
                || !reportingConfiguration.isGoogleAdsEnabled()
                || isBlank(reportingConfiguration.getGoogleAdsToken())) {
            return false;
        }
        return reportingConfiguration.getGoogleAdsToken().equals(token);
    }

    @DynamoDBIgnore
    public boolean isPositionConsolidationEnabled() {
        return Optional.ofNullable(invoicingConfiguration)
                .map(InvoicingConfiguration::isPositionsConsolidation)
                .orElse(false);
    }

    @DynamoDBIgnore
    public FulfilmentType getDefaultFulfilmentType() {
        return Optional.ofNullable(fulfilmentConfiguration)
                .map(FulfilmentConfiguration::getDefaultFulfilmentType)
                .orElse(FulfilmentType.WarehouseFulfilment);
    }

    @DynamoDBIgnore
    public boolean supportsNotification(EmailNotificationType type) {
        return clientNotificationsConfiguration != null && clientNotificationsConfiguration.supports(type);
    }

    @DynamoDBIgnore
    public boolean hasNotificationSender() {
        return clientNotificationsConfiguration != null && clientNotificationsConfiguration.hasSender();
    }

    /**
     * Turns on the {@code ORDER_RECEIPT} e-mail, creating the client notifications configuration if the store has
     * none yet. Called whenever e-receipts are enabled for the first time (the settings form and the demo seeder
     * alike), so a store never starts raising a permanent {@code EMAIL_NOT_SENT} alert on its first fiscalised
     * receipt for lack of an e-mail type to send. Idempotent: a store that already supports the type is untouched.
     */
    public void enableOrderReceiptEmailNotification() {
        if (clientNotificationsConfiguration == null) {
            clientNotificationsConfiguration = new ClientNotificationsConfiguration();
        }
        if (!clientNotificationsConfiguration.supports(EmailNotificationType.ORDER_RECEIPT)) {
            clientNotificationsConfiguration.enableNotification(EmailNotificationType.ORDER_RECEIPT,
                    EmailNotificationType.ORDER_RECEIPT.getTemplateName());
        }
    }

    public void enableClientShippingAddressChangeNotifications() {
        if (clientNotificationsConfiguration == null) {
            clientNotificationsConfiguration = new ClientNotificationsConfiguration();
        }
        for (EmailNotificationType type : List.of(EmailNotificationType.CLIENT_VERIFICATION_CODE, EmailNotificationType.ORDER_SHIPPING_ADDRESS_CHANGED)) {
            if (!clientNotificationsConfiguration.supports(type)) {
                clientNotificationsConfiguration.enableNotification(type, type.getTemplateName());
            }
        }
    }

    @DynamoDBIgnore
    public String getClientContactEmail() {
        if (clientNotificationsConfiguration != null && !isBlank(clientNotificationsConfiguration.getReplyToEmail())) {
            return clientNotificationsConfiguration.getReplyToEmail();
        }
        if (billingDetails != null && !isBlank(billingDetails.getEmail())) {
            return billingDetails.getEmail();
        }
        return null;
    }

    @DynamoDBIgnore
    public boolean isClientOrderPageEnabled() {
        return Optional.ofNullable(fulfilmentConfiguration)
                .map(FulfilmentConfiguration::isClientOrderPageEnabled)
                .orElse(false);
    }

    @DynamoDBIgnore
    public boolean isClientShippingAddressChangeEnabled() {
        return isClientOrderPageEnabled() && Optional.ofNullable(fulfilmentConfiguration)
                .map(FulfilmentConfiguration::isClientShippingAddressChangeEnabled)
                .orElse(false);
    }

    @DynamoDBIgnore
    public boolean isClientPreferredShippingDateEnabled() {
        return isClientOrderPageEnabled() && Optional.ofNullable(fulfilmentConfiguration)
                .map(FulfilmentConfiguration::isClientPreferredShippingDateEnabled)
                .orElse(false);
    }

    @DynamoDBIgnore
    public Set<DayOfWeek> preferredShippingDaysFor(ShipmentType type) {
        return Optional.ofNullable(fulfilmentConfiguration)
                .map(configuration -> configuration.preferredShippingDaysFor(type))
                .orElse(FulfilmentConfiguration.DEFAULT_PREFERRED_SHIPPING_DAYS);
    }

    @DynamoDBIgnore
    public List<String> getEnabledCategories() {
        return Optional.ofNullable(fulfilmentConfiguration)
                .map(FulfilmentConfiguration::getEnabledCategories)
                .orElse(Collections.emptyList());
    }

    @DynamoDBIgnore
    public List<String> getEnabledProviders() {
        return supplierNamesMatching(connection -> true);
    }

    @DynamoDBIgnore
    public boolean isEnabledSupplier(String supplier) {
        return getEnabledProviders().stream().anyMatch(supplier::equalsIgnoreCase);
    }

    @DynamoDBIgnore
    public List<String> getOwnSupplierNames() {
        return supplierNamesByMode(ConnectionMode.OWN);
    }

    @DynamoDBIgnore
    public boolean isOwnSupplier(String supplier) {
        return getOwnSupplierNames().stream().anyMatch(supplier::equalsIgnoreCase);
    }

    @DynamoDBIgnore
    public List<String> getGlobalSupplierNames() {
        return supplierNamesByMode(ConnectionMode.GLOBAL);
    }

    @DynamoDBIgnore
    public boolean isGlobalSupplier(String supplier) {
        return getGlobalSupplierNames().stream().anyMatch(supplier::equalsIgnoreCase);
    }

    @DynamoDBIgnore
    public List<String> getManualSupplierNames() {
        return supplierNamesByMode(ConnectionMode.MANUAL);
    }

    @DynamoDBIgnore
    public boolean isManualSupplier(String supplier) {
        return getManualSupplierNames().stream().anyMatch(supplier::equalsIgnoreCase);
    }

    @DynamoDBIgnore
    public List<String> getOwnAndManualSupplierNames() {
        return supplierNamesMatching(connection ->
                connection.getMode() == ConnectionMode.OWN || connection.getMode() == ConnectionMode.MANUAL);
    }

    @DynamoDBIgnore
    public List<String> ownAndManualSupplierNames(SupplierScope scope) {
        return supplierNamesMatching(connection ->
                (connection.getMode() == ConnectionMode.OWN || connection.getMode() == ConnectionMode.MANUAL)
                        && scope.includes(connection));
    }

    @DynamoDBIgnore
    public boolean hasOwnOrManualSupplierConnections() {
        return !getOwnAndManualSupplierNames().isEmpty();
    }

    @DynamoDBIgnore
    public List<StoreSupplierConnection> getSupplierConnections() {
        return Optional.ofNullable(fulfilmentConfiguration)
                .map(FulfilmentConfiguration::getSupplierConnections)
                .orElse(Collections.emptyList());
    }

    @DynamoDBIgnore
    public List<StoreSupplierConnection> getOwnAndManualConnections() {
        return getSupplierConnections()
                .stream()
                .filter(connection -> connection.getMode() == ConnectionMode.OWN
                        || connection.getMode() == ConnectionMode.MANUAL)
                .collect(Collectors.toList());
    }

    @DynamoDBIgnore
    public boolean allocatesOrdersToSuppliersAutomatically() {
        return getSupplierConnections().stream().anyMatch(StoreSupplierConnection::allocatesOrdersAutomatically);
    }

    @DynamoDBIgnore
    public List<String> supplierNames(ConnectionMode mode, SupplierScope scope) {
        return supplierNamesMatching(connection -> connection.getMode() == mode && scope.includes(connection));
    }

    @DynamoDBIgnore
    public boolean hasOwnSupplierConnections() {
        return !getOwnSupplierNames().isEmpty();
    }

    @DynamoDBIgnore
    public boolean canUseGlobalSuppliers() {
        return Optional.ofNullable(fulfilmentConfiguration)
                .map(FulfilmentConfiguration::isCanUseGlobalSuppliers)
                .orElse(false);
    }

    @DynamoDBIgnore
    public Optional<Integer> getInventoryCacheTtlMinutes() {
        return Optional.ofNullable(fulfilmentConfiguration)
                .map(FulfilmentConfiguration::getInventoryCacheTtlMinutes);
    }

    private List<String> supplierNamesByMode(ConnectionMode mode) {
        return supplierNamesMatching(connection -> connection.getMode() == mode);
    }

    private List<String> supplierNamesMatching(Predicate<StoreSupplierConnection> filter) {
        return getSupplierConnections()
                .stream()
                .filter(filter)
                .map(StoreSupplierConnection::getSupplierName)
                .collect(Collectors.toList());
    }

    @DynamoDBIgnore
    public List<ShippingDetails> getPickUpAddresses() {
        return Optional.ofNullable(shippingConfiguration)
                .map(ShippingConfiguration::getPickUpAddresses)
                .orElse(Collections.emptyList())
                .stream()
                .sorted(Comparator.comparing(ShippingDetails::is_default).reversed())
                .collect(Collectors.toList());
    }

    @DynamoDBIgnore
    public ShippingDetails getPickUpAddress(String pickupAddressId) {
        return Optional.ofNullable(shippingConfiguration)
                .map(config -> config.getPickUpAddress(pickupAddressId))
                .orElse(null);
    }

    @DynamoDBIgnore
    public Optional<ShippingDetails> getDefaultPickupAddress() {
        return Optional.ofNullable(shippingConfiguration).flatMap(ShippingConfiguration::getDefaultPickUpAddress);
    }

    @DynamoDBIgnore
    public Optional<ShippingDetails> getDefaultSenderAddress() {
        return Optional.ofNullable(shippingConfiguration).flatMap(ShippingConfiguration::getDefaultSenderAddress);
    }

    @DynamoDBIgnore
    public List<PackageTemplate> getPackageTemplates() {
        return Optional.ofNullable(shippingConfiguration)
                .map(ShippingConfiguration::getPackageTemplates)
                .orElse(Collections.emptyList())
                .stream()
                .sorted(Comparator.comparing(PackageTemplate::isDefault).reversed())
                .collect(Collectors.toList());
    }

    @DynamoDBIgnore
    public PackageTemplate getPackageTemplate(String packageTemplateId) {
        return Optional.ofNullable(shippingConfiguration)
                .map(config -> config.getPackageTemplate(packageTemplateId))
                .orElseThrow(() -> new IllegalArgumentException("Invalid packageTemplateId"));
    }
}
