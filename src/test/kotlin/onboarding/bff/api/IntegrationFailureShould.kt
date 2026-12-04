package onboarding.bff.api

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.matching
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.stubbing.Scenario
import io.agroal.api.AgroalDataSource
import io.quarkus.cache.Cache
import io.quarkus.cache.CacheName
import io.quarkus.test.common.QuarkusTestResource
import io.quarkus.test.common.http.TestHTTPEndpoint
import io.quarkus.test.junit.QuarkusTest
import io.restassured.RestAssured.given
import io.restassured.http.ContentType
import io.restassured.response.ValidatableResponse
import jakarta.inject.Inject
import onboarding.bff.api.resources.OnboardingsResource
import onboarding.bff.configs.IntegrationMockTestResource
import onboarding.bff.configs.PostgresTestResource
import onboarding.bff.configs.RecaptchaTestResource
import onboarding.bff.configs.RestAssuredTestResource
import onboarding.bff.core.flow.countRows
import onboarding.bff.core.flow.insertFlow
import onboarding.bff.core.flow.integrationAnswer
import onboarding.bff.core.flow.runSql
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

private const val INTEGRATION_PATH = "/post-onboarding"

@QuarkusTest
@QuarkusTestResource(RestAssuredTestResource::class)
@QuarkusTestResource(PostgresTestResource::class)
@QuarkusTestResource(RecaptchaTestResource::class)
@QuarkusTestResource(IntegrationMockTestResource::class)
@TestHTTPEndpoint(OnboardingsResource::class)
class IntegrationFailureShould {
    @Inject
    private lateinit var dataSource: AgroalDataSource

    @CacheName("flows")
    private lateinit var flowCache: Cache

    @CacheName("newest-flows")
    private lateinit var newestFlowCache: Cache

    private lateinit var thirdParty: WireMockServer

    @BeforeEach
    fun seedFlow() {
        thirdParty.resetAll()
        dataSource.insertFlow("integration-on-last-step.json")
    }

    @AfterEach
    fun cleanUp() {
        dataSource.runSql("DELETE FROM onboardings")
        dataSource.runSql("DELETE FROM flow_definitions")
        flowCache.invalidateAll().await().indefinitely()
        newestFlowCache.invalidateAll().await().indefinitely()
    }

    @Test
    fun `return the payload of a step that asks for a challenge`() {
        // Given
        dataSource.insertFlow("integration-on-challenge-step.json")
        thirdParty.stubFor(
            post(urlEqualTo(INTEGRATION_PATH)).willReturn(aResponse().withBody(integrationAnswer("account.json"))),
        )
        val jwt = post("", """{"type": "INTEGRATIONCHALLENGE"}""", 200).extract().path<String>("session.jwt")
        post("/steps", submitEmailBody(jwt), 200)

        // When
        val challenge = post("/steps", """{"stepId": "details", "session": {"jwt": "$jwt"}, "userInput": {}}""", 200)

        // Then
        assertThat(challenge.extract().path<String>("nextStep.next")).isEqualTo("INITIATE")
        assertThat(challenge.extract().path<Map<String, Any>>("nextStep.payload"))
            .containsEntry("message", "Tell us more")
            .containsEntry("accessCode", "acc-1")
    }

    @Test
    fun `refuse to start a flow that gives its first step an integration, and call nobody`() {
        // Given
        dataSource.insertFlow("invalid/integration-on-first-step.json")

        // When
        post("", """{"type": "PERSONAL"}""", 500)

        // Then
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isZero()
        thirdParty.verify(0, postRequestedFor(urlEqualTo(INTEGRATION_PATH)))
    }

    @Test
    fun `fill the step from a mapped error answer that is not JSON`() {
        // Given
        thirdParty.stubFor(
            post(urlEqualTo(INTEGRATION_PATH)).willReturn(
                aResponse().withStatus(404).withHeader("X-Code", "C42").withBody("no such customer"),
            ),
        )

        // When
        val completed = submitEmail(start(), 200)

        // Then
        assertThat(completed.extract().path<Map<String, Any>>("nextStep.payload"))
            .containsOnlyKeys("message", "code", "httpStatus")
            .containsEntry("message", "no such customer")
            .containsEntry("code", "C42")
            .containsEntry("httpStatus", 404)
        thirdParty.verify(1, postRequestedFor(urlEqualTo(INTEGRATION_PATH)))
    }

    @Test
    fun `read a redirect instead of following it`() {
        // Given
        thirdParty.stubFor(
            post(
                urlEqualTo(INTEGRATION_PATH),
            ).willReturn(aResponse().withStatus(303).withHeader("Location", "/elsewhere")),
        )

        // When
        val completed = submitEmail(start(), 200)

        // Then
        assertThat(completed.extract().path<String>("nextStep.payload.call.url")).isEqualTo("/elsewhere")
        thirdParty.verify(1, postRequestedFor(urlEqualTo(INTEGRATION_PATH)))
        thirdParty.verify(0, getRequestedFor(urlEqualTo("/elsewhere")))
    }

    @Test
    fun `not retry a status the flow maps, even a 5xx`() {
        // Given
        thirdParty.stubFor(post(urlEqualTo(INTEGRATION_PATH)).willReturn(aResponse().withStatus(503)))

        // When
        val completed = submitEmail(start(), 200)

        // Then
        assertThat(completed.extract().path<String>("nextStep.payload.message")).isEqualTo("try later")
        thirdParty.verify(1, postRequestedFor(urlEqualTo(INTEGRATION_PATH)))
    }

    @Test
    fun `call the third party again whenever the final step is returned, with the same key`() {
        // Given
        thirdParty.stubFor(
            post(urlEqualTo(INTEGRATION_PATH)).willReturn(aResponse().withBody(integrationAnswer("account.json"))),
        )
        val jwt = start()
        submitEmail(jwt, 200)

        // When
        val resumed = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200)

        // Then
        assertThat(resumed.extract().path<String>("nextStep.payload.accessCode")).isEqualTo("acc-1")
        val keys = thirdParty.allServeEvents.map { it.request.getHeader("Idempotency-Key") }
        assertThat(keys).hasSize(2).containsOnly(keys.first())
    }

    @Test
    fun `retry after an error answer and succeed`() {
        // Given
        thirdParty.stubFor(
            post(urlEqualTo(INTEGRATION_PATH))
                .inScenario("flaky")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(500))
                .willSetStateTo("second"),
        )
        thirdParty.stubFor(
            post(urlEqualTo(INTEGRATION_PATH))
                .inScenario("flaky")
                .whenScenarioStateIs("second")
                .willReturn(aResponse().withBody(integrationAnswer("account.json"))),
        )

        // When
        val completed = submitEmail(start(), 200)

        // Then
        assertThat(completed.extract().path<String>("nextStep.payload.accessCode")).isEqualTo("acc-1")
        thirdParty.verify(
            2,
            postRequestedFor(
                urlEqualTo(INTEGRATION_PATH),
            ).withHeader("Authorization", equalTo("Bearer integration-secret")),
        )
    }

    @Test
    fun `give up after the retries and answer 500, leaving the onboarding completed`() {
        // Given
        thirdParty.stubFor(post(urlEqualTo(INTEGRATION_PATH)).willReturn(aResponse().withStatus(500)))
        val jwt = start()

        // When
        val failed = submitEmail(jwt, 500)

        // Then
        assertThat(failed.errorCode()).isEqualTo("INTEGRATION_UNAVAILABLE")
        thirdParty.verify(3, postRequestedFor(urlEqualTo(INTEGRATION_PATH)))
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = 'COMPLETED'")).isEqualTo(1)
    }

    @Test
    fun `retry a timeout`() {
        // Given
        thirdParty.stubFor(
            post(
                urlEqualTo(INTEGRATION_PATH),
            ).willReturn(aResponse().withBody(integrationAnswer("account.json")).withFixedDelay(2000)),
        )

        // When
        val failed = submitEmail(start(), 500)

        // Then
        assertThat(failed.errorCode()).isEqualTo("INTEGRATION_UNAVAILABLE")
        thirdParty.verify(3, postRequestedFor(urlEqualTo(INTEGRATION_PATH)))
    }

    @Test
    fun `not retry an answer saying the request is wrong`() {
        // Given
        thirdParty.stubFor(post(urlEqualTo(INTEGRATION_PATH)).willReturn(aResponse().withStatus(400)))

        // When
        val failed = submitEmail(start(), 500)

        // Then
        assertThat(failed.errorCode()).isEqualTo("INTEGRATION_UNAVAILABLE")
        thirdParty.verify(1, postRequestedFor(urlEqualTo(INTEGRATION_PATH)))
    }

    @Test
    fun `fail when the answer misses a mapped field`() {
        // Given
        thirdParty.stubFor(
            post(
                urlEqualTo(INTEGRATION_PATH),
            ).willReturn(aResponse().withBody(integrationAnswer("account-link-only.json"))),
        )

        // When
        val failed = submitEmail(start(), 500)

        // Then
        assertThat(failed.errorCode()).isEqualTo("INTEGRATION_UNAVAILABLE")
    }

    private fun submitEmailBody(jwt: String) = """{"stepId": "email", "session": {"jwt": "$jwt"}, "userInput": {}}"""

    @Test
    fun `keep the onboarding where it was when an internal step fails, and run it again on resume`() {
        // Given
        dataSource.insertFlow("internal-after-first-step.json")
        thirdParty.stubFor(post(urlEqualTo("/risk")).willReturn(aResponse().withStatus(500)))
        val jwt = post("", """{"type": "RISKED_FIRST"}""", 200).extract().path<String>("session.jwt")
        val failed =
            post(
                "/steps",
                """{"stepId": "phone", "session": {"jwt": "$jwt"}, "userInput": {"number": "+31612345678"}}""",
                500,
            )
        thirdParty.stubFor(
            post(urlEqualTo("/risk")).willReturn(aResponse().withBody(integrationAnswer("score-90.json"))),
        )

        // When
        val resumed = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200)

        // Then
        assertThat(failed.errorCode()).isEqualTo("INTEGRATION_UNAVAILABLE")
        assertThat(resumed.extract().path<String>("nextStep.id")).isEqualTo("approved")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = 'COMPLETED'")).isEqualTo(1)
    }

    @ParameterizedTest
    @CsvSource("404, empty-answer.json", "200, empty-answer.json")
    fun `fail the onboarding for good when an internal step gets an answer that can never work`(
        status: Int,
        answerFile: String,
    ) {
        // Given
        dataSource.insertFlow("internal-after-first-step.json")
        thirdParty.stubFor(
            post(
                urlEqualTo("/risk"),
            ).willReturn(aResponse().withStatus(status).withBody(integrationAnswer(answerFile))),
        )
        val jwt = post("", """{"type": "RISKED_FIRST"}""", 200).extract().path<String>("session.jwt")

        // When
        val failed =
            post(
                "/steps",
                """{"stepId": "phone", "session": {"jwt": "$jwt"}, "userInput": {"number": "+31612345678"}}""",
                409,
            )
        val resumed = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 409)

        // Then
        assertThat(failed.errorCode()).isEqualTo("ONBOARDING_FAILED")
        assertThat(resumed.errorCode()).isEqualTo("ONBOARDING_FAILED")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = 'FAILED'")).isEqualTo(1)
        thirdParty.verify(1, postRequestedFor(urlEqualTo("/risk")))
    }

    private fun start(): String = post("", """{"type": "INTEGRATED"}""", 200).extract().path("session.jwt")

    private fun submitEmail(
        jwt: String,
        expectedStatus: Int,
    ): ValidatableResponse = post("/steps", submitEmailBody(jwt), expectedStatus)

    private fun post(
        path: String,
        body: String,
        expectedStatus: Int,
    ): ValidatableResponse =
        given()
            .contentType(ContentType.JSON)
            .body(body)
            .`when`()
            .post(path)
            .then()
            .statusCode(expectedStatus)

    private fun ValidatableResponse.errorCode(): String = extract().path("error.code")
}
