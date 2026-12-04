package onboarding.bff.integrations.rest

import io.smallrye.config.ConfigMapping
import java.time.Duration

@ConfigMapping(prefix = "onboarding.integration")
interface RestIntegrationConfig {
    fun httpPoolSize(): Int

    fun bulkheadLimit(): Int

    fun retryDelay(): Duration

    fun breakerRequestVolume(): Int

    fun breakerFailureRatio(): Double

    fun breakerOpenDuration(): Duration
}
