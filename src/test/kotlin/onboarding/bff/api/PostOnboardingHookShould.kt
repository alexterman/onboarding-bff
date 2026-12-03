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
import onboarding.bff.core.flow.runSql
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

private const val HOOK_PATH = "/post-onboarding"

@QuarkusTest
@QuarkusTestResource(RestAssuredTestResource::class)
@QuarkusTestResource(PostgresTestResource::class)
@QuarkusTestResource(RecaptchaTestResource::class)
@QuarkusTestResource(IntegrationMockTestResource::class)
@TestHTTPEndpoint(OnboardingsResource::class)
class PostOnboardingHookShould {
    @Inject
    private lateinit var dataSource: AgroalDataSource

    @CacheName("flows")
    private lateinit var flowCache: Cache

    @CacheName("newest-flows")
    private lateinit var newestFlowCache: Cache

    private lateinit var hook: WireMockServer

    @BeforeEach
    fun seedFlow() {
        hook.resetAll()
        dataSource.insertFlow("post-onboarding-hook.json")
    }

    @AfterEach
    fun cleanUp() {
        dataSource.runSql("DELETE FROM onboardings")
        dataSource.runSql("DELETE FROM flow_definitions")
        flowCache.invalidateAll().await().indefinitely()
        newestFlowCache.invalidateAll().await().indefinitely()
    }

    @Test
    fun `fill the final step with the answer of the third party, and nothing it did not map`() {
        // Given
        hook.stubFor(
            post(urlEqualTo(HOOK_PATH)).willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(hookAnswer("account-with-unmapped-field.json")),
            ),
        )
        val jwt = start()

        // When
        val completed = submitEmail(jwt, 200)

        // Then
        val payload = completed.extract().path<Map<String, Any>>("nextStep.payload")
        assertThat(payload).containsEntry("message", "Your account is ready")
        assertThat(payload).containsEntry("accessCode", "acc-8841")
        assertThat(payload).containsEntry("call", mapOf("method" to "GET", "url" to "/account"))
        assertThat(payload).doesNotContainKey("internalRef")
        hook.verify(
            1,
            postRequestedFor(urlEqualTo(HOOK_PATH))
                .withHeader("Authorization", equalTo("Bearer hook-secret"))
                .withHeader("X-Flow", equalTo("HOOKED"))
                .withHeader("X-Onboarding-ID", matching("[0-9a-f-]{36}"))
                .withHeader("Idempotency-Key", matching("[0-9a-f-]{36}:completed"))
                .withRequestBody(matching(".*\"flowType\":\"HOOKED\".*\"flowVersion\":\"1\".*")),
        )
    }

    @Test
    fun `call the third party when a step in the middle of the flow is returned`() {
        // Given
        dataSource.insertFlow("integration-on-middle-step.json")
        hook.stubFor(post(urlEqualTo(HOOK_PATH)).willReturn(aResponse().withBody(hookAnswer("account.json"))))
        val jwt = post("", """{"type": "MIDDLE"}""", 200).extract().path<String>("session.jwt")

        // When
        val details = post("/steps", submitEmailBody(jwt), 200)

        // Then
        assertThat(details.extract().path<String>("nextStep.id")).isEqualTo("details")
        assertThat(details.extract().path<Map<String, Any>>("nextStep.payload"))
            .containsEntry("message", "Tell us more")
            .containsEntry("accessCode", "acc-1")
        hook.verify(1, postRequestedFor(urlEqualTo(HOOK_PATH)))
    }

    @Test
    fun `return the payload of a step that asks for a challenge`() {
        // Given
        dataSource.insertFlow("integration-on-challenge-step.json")
        hook.stubFor(post(urlEqualTo(HOOK_PATH)).willReturn(aResponse().withBody(hookAnswer("account.json"))))
        val jwt = post("", """{"type": "HOOKCHALLENGE"}""", 200).extract().path<String>("session.jwt")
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
        hook.verify(0, postRequestedFor(urlEqualTo(HOOK_PATH)))
    }

    @Test
    fun `fill the step from a mapped error answer that is not JSON`() {
        // Given
        hook.stubFor(
            post(urlEqualTo(HOOK_PATH)).willReturn(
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
        hook.verify(1, postRequestedFor(urlEqualTo(HOOK_PATH)))
    }

    @Test
    fun `read a redirect instead of following it`() {
        // Given
        hook.stubFor(
            post(urlEqualTo(HOOK_PATH)).willReturn(aResponse().withStatus(303).withHeader("Location", "/elsewhere")),
        )

        // When
        val completed = submitEmail(start(), 200)

        // Then
        assertThat(completed.extract().path<String>("nextStep.payload.call.url")).isEqualTo("/elsewhere")
        hook.verify(1, postRequestedFor(urlEqualTo(HOOK_PATH)))
        hook.verify(0, getRequestedFor(urlEqualTo("/elsewhere")))
    }

    @Test
    fun `not retry a status the flow maps, even a 5xx`() {
        // Given
        hook.stubFor(post(urlEqualTo(HOOK_PATH)).willReturn(aResponse().withStatus(503)))

        // When
        val completed = submitEmail(start(), 200)

        // Then
        assertThat(completed.extract().path<String>("nextStep.payload.message")).isEqualTo("try later")
        hook.verify(1, postRequestedFor(urlEqualTo(HOOK_PATH)))
    }

    @Test
    fun `call the third party again whenever the final step is returned, with the same key`() {
        // Given
        hook.stubFor(post(urlEqualTo(HOOK_PATH)).willReturn(aResponse().withBody(hookAnswer("account.json"))))
        val jwt = start()
        submitEmail(jwt, 200)

        // When
        val resumed = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200)

        // Then
        assertThat(resumed.extract().path<String>("nextStep.payload.accessCode")).isEqualTo("acc-1")
        val keys = hook.allServeEvents.map { it.request.getHeader("Idempotency-Key") }
        assertThat(keys).hasSize(2).containsOnly(keys.first())
    }

    @Test
    fun `retry after an error answer and succeed`() {
        // Given
        hook.stubFor(
            post(urlEqualTo(HOOK_PATH))
                .inScenario("flaky")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(500))
                .willSetStateTo("second"),
        )
        hook.stubFor(
            post(urlEqualTo(HOOK_PATH))
                .inScenario("flaky")
                .whenScenarioStateIs("second")
                .willReturn(aResponse().withBody(hookAnswer("account.json"))),
        )

        // When
        val completed = submitEmail(start(), 200)

        // Then
        assertThat(completed.extract().path<String>("nextStep.payload.accessCode")).isEqualTo("acc-1")
        hook.verify(2, postRequestedFor(urlEqualTo(HOOK_PATH)))
    }

    @Test
    fun `give up after the retries and answer 500, leaving the onboarding completed`() {
        // Given
        hook.stubFor(post(urlEqualTo(HOOK_PATH)).willReturn(aResponse().withStatus(500)))
        val jwt = start()

        // When
        val failed = submitEmail(jwt, 500)

        // Then
        assertThat(failed.errorCode()).isEqualTo("INTEGRATION_UNAVAILABLE")
        hook.verify(3, postRequestedFor(urlEqualTo(HOOK_PATH)))
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = 'COMPLETED'")).isEqualTo(1)
    }

    @Test
    fun `retry a timeout`() {
        // Given
        hook.stubFor(
            post(
                urlEqualTo(HOOK_PATH),
            ).willReturn(aResponse().withBody(hookAnswer("account.json")).withFixedDelay(2000)),
        )

        // When
        val failed = submitEmail(start(), 500)

        // Then
        assertThat(failed.errorCode()).isEqualTo("INTEGRATION_UNAVAILABLE")
        hook.verify(3, postRequestedFor(urlEqualTo(HOOK_PATH)))
    }

    @Test
    fun `not retry an answer saying the request is wrong`() {
        // Given
        hook.stubFor(post(urlEqualTo(HOOK_PATH)).willReturn(aResponse().withStatus(400)))

        // When
        val failed = submitEmail(start(), 500)

        // Then
        assertThat(failed.errorCode()).isEqualTo("INTEGRATION_UNAVAILABLE")
        hook.verify(1, postRequestedFor(urlEqualTo(HOOK_PATH)))
    }

    @Test
    fun `fail when the answer misses a mapped field`() {
        // Given
        hook.stubFor(post(urlEqualTo(HOOK_PATH)).willReturn(aResponse().withBody(hookAnswer("account-link-only.json"))))

        // When
        val failed = submitEmail(start(), 500)

        // Then
        assertThat(failed.errorCode()).isEqualTo("INTEGRATION_UNAVAILABLE")
    }

    private fun hookAnswer(name: String): String = object {}.javaClass.getResource("/hook-answers/$name")!!.readText()

    private fun submitEmailBody(jwt: String) = """{"stepId": "email", "session": {"jwt": "$jwt"}, "userInput": {}}"""

    private fun start(): String = post("", """{"type": "HOOKED"}""", 200).extract().path("session.jwt")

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
