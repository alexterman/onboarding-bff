package onboarding.bff.integrations.recaptcha

import io.smallrye.config.ConfigMapping
import io.smallrye.config.WithDefault
import java.time.Duration
import java.util.Optional

@ConfigMapping(prefix = "onboarding.challenge.recaptcha-google")
interface RecaptchaConfig {
    fun projectId(): Optional<String>

    fun siteKey(): Optional<String>

    fun credentialsFile(): Optional<String>

    @WithDefault("ONBOARDING")
    fun action(): String

    @WithDefault("0.5")
    fun minimumScore(): Float

    @WithDefault("PT5S")
    fun timeout(): Duration
}
