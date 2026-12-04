package onboarding.bff.configs

import io.quarkus.test.junit.QuarkusTestProfile

class LowLimitsProfile : QuarkusTestProfile {
    override fun getConfigOverrides(): Map<String, String> =
        mapOf(
            "onboarding.integration.bulkhead-limit" to "2",
            "onboarding.integration.breaker-request-volume" to "4",
            "onboarding.integration.breaker-failure-ratio" to "0.5",
            "onboarding.integration.breaker-open-duration" to "PT30S",
        )
}
