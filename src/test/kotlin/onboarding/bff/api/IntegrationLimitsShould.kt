package onboarding.bff.api

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import io.agroal.api.AgroalDataSource
import io.micrometer.core.instrument.MeterRegistry
import io.quarkus.cache.Cache
import io.quarkus.cache.CacheName
import io.quarkus.test.common.QuarkusTestResource
import io.quarkus.test.common.http.TestHTTPEndpoint
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.TestProfile
import io.restassured.RestAssured.given
import io.restassured.http.ContentType
import io.restassured.response.ValidatableResponse
import jakarta.inject.Inject
import onboarding.bff.api.resources.OnboardingsResource
import onboarding.bff.configs.IntegrationMockTestResource
import onboarding.bff.configs.LowLimitsProfile
import onboarding.bff.configs.PostgresTestResource
import onboarding.bff.configs.RecaptchaTestResource
import onboarding.bff.configs.RestAssuredTestResource
import onboarding.bff.core.flow.insertFlow
import onboarding.bff.core.flow.integrationAnswer
import onboarding.bff.core.flow.runSql
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

private const val INTEGRATION_PATH = "/post-onboarding"

@QuarkusTest
@TestProfile(LowLimitsProfile::class)
@QuarkusTestResource(RestAssuredTestResource::class)
@QuarkusTestResource(PostgresTestResource::class)
@QuarkusTestResource(RecaptchaTestResource::class)
@QuarkusTestResource(IntegrationMockTestResource::class)
@TestHTTPEndpoint(OnboardingsResource::class)
class IntegrationLimitsShould {
    @Inject
    private lateinit var dataSource: AgroalDataSource

    @Inject
    private lateinit var meters: MeterRegistry

    @CacheName("flows")
    private lateinit var flowCache: Cache

    @CacheName("newest-flows")
    private lateinit var newestFlowCache: Cache

    private lateinit var thirdParty: WireMockServer

    @BeforeEach
    fun seedFlows() {
        thirdParty.resetAll()
        dataSource.insertFlow("integration-on-last-step.json")
        dataSource.insertFlow("integration-on-other-host.json")
    }

    @AfterEach
    fun cleanUp() {
        dataSource.runSql("DELETE FROM onboardings")
        dataSource.runSql("DELETE FROM flow_definitions")
        flowCache.invalidateAll().await().indefinitely()
        newestFlowCache.invalidateAll().await().indefinitely()
    }

    @Test
    fun `refuse calls to a host beyond the limit at the same time`() {
        // Given
        thirdParty.stubFor(
            post(urlEqualTo(INTEGRATION_PATH))
                .willReturn(aResponse().withBody(integrationAnswer("account.json")).withFixedDelay(500)),
        )
        val sessions = (1..6).map { start("INTEGRATED") }

        // When
        val statuses =
            Executors.newVirtualThreadPerTaskExecutor().use { executor ->
                sessions
                    .map { jwt -> CompletableFuture.supplyAsync({ submitEmail(jwt).extract().statusCode() }, executor) }
                    .map { it.join() }
            }

        // Then
        assertThat(statuses.count { it == 200 }).isEqualTo(2)
        assertThat(statuses.count { it == 500 }).isEqualTo(4)
    }

    @Test
    fun `stop calling a host that keeps failing, and publish metrics for it`() {
        // Given
        thirdParty.stubFor(post(urlEqualTo(INTEGRATION_PATH)).willReturn(aResponse().withStatus(500)))
        val sessions = (1..3).map { start("OTHERHOST") }

        // When
        val statuses = sessions.map { submitEmail(it).extract().statusCode() }

        // Then
        assertThat(statuses).containsOnly(500)
        thirdParty.verify(4, postRequestedFor(urlEqualTo(INTEGRATION_PATH)))
        assertThat(meters.meters.map { it.id.name }).contains("ft.circuitbreaker.state.total", "ft.retry.retries.total")
    }

    private fun start(type: String): String = post("", """{"type": "$type"}""").extract().path("session.jwt")

    private fun submitEmail(jwt: String): ValidatableResponse =
        post("/steps", """{"stepId": "email", "session": {"jwt": "$jwt"}, "userInput": {}}""")

    private fun post(
        path: String,
        body: String,
    ): ValidatableResponse =
        given()
            .contentType(ContentType.JSON)
            .body(body)
            .`when`()
            .post(path)
            .then()
}
