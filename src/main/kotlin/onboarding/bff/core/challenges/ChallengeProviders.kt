package onboarding.bff.core.challenges

import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance

@ApplicationScoped
class ChallengeProviders(
    private val providers: Instance<ChallengeProvider>,
) {
    fun isAvailable(providerName: String): Boolean = find(providerName) != null

    fun get(providerName: String): ChallengeProvider =
        find(providerName) ?: error("Challenge provider '$providerName' is not available")

    private fun find(providerName: String): ChallengeProvider? =
        providers.firstOrNull { it.name == providerName && it.isConfigured }
}
