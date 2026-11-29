package onboarding.bff.core.challenges

import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance

private val logger = KotlinLogging.logger {}

@ApplicationScoped
class ChallengeProviders(
    private val providers: Instance<ChallengeProvider>,
) {
    fun isAvailable(providerName: String): Boolean {
        logger.debug { "isAvailable [provider: $providerName]" }
        val isAvailable = find(providerName) != null
        logger.debug { "isAvailable returns $isAvailable" }

        return isAvailable
    }

    fun get(providerName: String): ChallengeProvider =
        find(providerName) ?: error("Challenge provider '$providerName' is not available")

    private fun find(providerName: String): ChallengeProvider? =
        providers.firstOrNull { it.name == providerName && it.isConfigured }
}
