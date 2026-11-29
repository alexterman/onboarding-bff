package onboarding.bff.configs

import com.google.api.gax.core.CredentialsProvider
import com.google.api.gax.core.NoCredentialsProvider
import com.google.api.gax.rpc.TransportChannelProvider
import com.google.cloud.recaptchaenterprise.v1.RecaptchaEnterpriseServiceSettings
import io.quarkus.test.Mock
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.integrations.recaptcha.RecaptchaConnection
import onboarding.bff.integrations.recaptcha.RecaptchaSettings
import org.eclipse.microprofile.config.inject.ConfigProperty

@Mock
@ApplicationScoped
class FakeRecaptchaConnection(
    @ConfigProperty(name = "test.recaptcha.port")
    private val port: Int,
) : RecaptchaConnection() {
    override fun credentialsProvider(settings: RecaptchaSettings): CredentialsProvider = NoCredentialsProvider.create()

    override fun transportChannelProvider(): TransportChannelProvider =
        RecaptchaEnterpriseServiceSettings
            .defaultGrpcTransportProviderBuilder()
            .setEndpoint("localhost:$port")
            .setChannelConfigurator { it.usePlaintext() }
            .build()
}
