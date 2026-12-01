package pl.commercelink.payments;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pl.commercelink.orders.PaymentSource;
import pl.commercelink.payments.api.PaymentMethod;
import pl.commercelink.payments.api.PaymentProvider;
import pl.commercelink.payments.api.PaymentProviderDescriptor;
import pl.commercelink.provider.ProviderConfigurationManager;
import pl.commercelink.provider.api.ProviderField;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(MockitoExtension.class)
class PaymentProviderFactoryTest {

    @Mock private ProviderConfigurationManager configurationManager;

    private PaymentProviderFactory factory;

    @BeforeEach
    void setUp() {
        Map<String, PaymentProviderDescriptor> descriptors = Map.of(
                "gateway", new Gateway(),
                "installments", new InstallmentsGateway());
        factory = new PaymentProviderFactory(configurationManager) {
            @Override
            public PaymentProviderDescriptor getDescriptor(String name) {
                return name == null ? null : descriptors.get(name);
            }
        };
    }

    @Test
    void providerThatDeclaresNothingTakesOnlinePayments() {
        // when / then
        assertThat(factory.paymentSourceOf("gateway")).isEqualTo(PaymentSource.OnlinePayment);
    }

    @Test
    void installmentProviderTakesInstallments() {
        // when / then
        assertThat(factory.paymentSourceOf("installments")).isEqualTo(PaymentSource.Installments);
    }

    @Test
    void providerWithoutAnAdapterTakesOnlinePayments() {
        // when / then
        assertThat(factory.paymentSourceOf("gone")).isEqualTo(PaymentSource.OnlinePayment);
        assertThat(factory.paymentSourceOf(null)).isEqualTo(PaymentSource.OnlinePayment);
    }

    private static class Gateway implements PaymentProviderDescriptor {
        @Override
        public String name() {
            return "gateway";
        }

        @Override
        public String displayName() {
            return "Gateway";
        }

        @Override
        public List<ProviderField> configurationFields() {
            return List.of();
        }

        @Override
        public PaymentProvider create(Map<String, String> configuration) {
            return request -> null;
        }
    }

    private static class InstallmentsGateway extends Gateway {
        @Override
        public PaymentMethod paymentMethod() {
            return PaymentMethod.INSTALLMENTS;
        }
    }
}
