package pl.commercelink.payments;

import org.springframework.stereotype.Service;
import pl.commercelink.orders.PaymentSource;
import pl.commercelink.payments.api.PaymentProvider;
import pl.commercelink.payments.api.PaymentProviderDescriptor;
import pl.commercelink.provider.ProviderConfigurationManager;
import pl.commercelink.provider.ProviderFactory;

@Service
public class PaymentProviderFactory extends ProviderFactory<PaymentProviderDescriptor, PaymentProvider> {

    public PaymentProviderFactory(ProviderConfigurationManager configurationManager) {
        super(PaymentProviderDescriptor.class, null, configurationManager);
    }

    public PaymentSource paymentSourceOf(String providerName) {
        PaymentProviderDescriptor descriptor = getDescriptor(providerName);
        if (descriptor == null) {
            return PaymentSource.OnlinePayment;
        }
        return switch (descriptor.paymentMethod()) {
            case ONLINE_PAYMENT -> PaymentSource.OnlinePayment;
            case INSTALLMENTS -> PaymentSource.Installments;
        };
    }
}
