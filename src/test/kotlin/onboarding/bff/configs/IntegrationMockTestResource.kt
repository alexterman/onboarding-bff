package onboarding.bff.configs

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.options
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager

class IntegrationMockTestResource : QuarkusTestResourceLifecycleManager {
    private val server = WireMockServer(options().port(PORT))

    override fun start(): Map<String, String> {
        server.start()

        return mapOf("INTEGRATION_TOKEN" to "integration-secret")
    }

    override fun inject(testInjector: QuarkusTestResourceLifecycleManager.TestInjector) {
        testInjector.injectIntoFields(
            server,
            QuarkusTestResourceLifecycleManager.TestInjector.MatchesType(WireMockServer::class.java),
        )
    }

    override fun stop() {
        server.stop()
    }

    companion object {
        const val PORT = 18101
    }
}
