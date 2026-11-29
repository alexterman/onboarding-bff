package onboarding.bff.integrations.recaptcha

import com.google.api.gax.core.CredentialsProvider
import com.google.api.gax.core.FixedCredentialsProvider
import com.google.api.gax.rpc.TransportChannelProvider
import com.google.auth.oauth2.ServiceAccountCredentials
import com.google.cloud.recaptchaenterprise.v1.RecaptchaEnterpriseServiceSettings
import jakarta.enterprise.context.ApplicationScoped
import java.io.File

private const val CLOUD_PLATFORM_SCOPE = "https://www.googleapis.com/auth/cloud-platform"

@ApplicationScoped
class RecaptchaConnection {
    fun credentialsProvider(settings: RecaptchaSettings): CredentialsProvider {
        val credentials =
            File(settings.credentialsFile).inputStream().use {
                ServiceAccountCredentials.fromStream(it).createScoped(CLOUD_PLATFORM_SCOPE)
            }
        return FixedCredentialsProvider.create(credentials)
    }

    fun transportChannelProvider(): TransportChannelProvider =
        RecaptchaEnterpriseServiceSettings.defaultTransportChannelProvider()
}
