package onboarding.bff.api

import io.agroal.api.AgroalDataSource
import io.grpc.Status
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
import onboarding.bff.configs.FakeRecaptcha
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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource

@QuarkusTest
@QuarkusTestResource(RestAssuredTestResource::class)
@QuarkusTestResource(PostgresTestResource::class)
@QuarkusTestResource(RecaptchaTestResource::class)
@TestHTTPEndpoint(OnboardingsResource::class)
class ChallengeStepShould {
    @Inject
    private lateinit var dataSource: AgroalDataSource

    @CacheName("flows")
    private lateinit var flowCache: Cache

    @CacheName("newest-flows")
    private lateinit var newestFlowCache: Cache

    private lateinit var google: FakeRecaptcha

    @BeforeEach
    fun seedFlows() {
        google.requests.clear()
        google.answerWith("passed.json")
        dataSource.insertFlow("captcha-blocking.json")
        dataSource.insertFlow("captcha-pass-through.json")
    }

    @AfterEach
    fun cleanUp() {
        dataSource.runSql("DELETE FROM onboardings")
        dataSource.runSql("DELETE FROM flow_definitions")
        flowCache.invalidateAll().await().indefinitely()
        newestFlowCache.invalidateAll().await().indefinitely()
    }

    @Test
    fun `give the app only the public settings of the provider`() {
        // When
        val started = start("CAPTCHA_BLOCKING")
        val resumed = post("/next-step", """{"session": {"jwt": "${started.jwt()}"}}""", 200)

        // Then
        listOf(started, resumed).forEach {
            val nextStep = it.extract().path<Map<String, Any>>("nextStep")
            assertThat(nextStep.keys)
                .containsExactlyInAnyOrder("id", "type", "schema", "challengeType", "provider", "config")
            assertThat(nextStep["challengeType"]).isEqualTo("CAPTCHA")
            assertThat(nextStep["provider"]).isEqualTo("RECAPTCHA_GOOGLE")
            assertThat(nextStep["config"])
                .isEqualTo(mapOf("siteKey" to "test-site-key", "action" to "ONBOARDING"))
        }
    }

    @Test
    fun `move on when the token passes the assessment and keep the score but not the token`() {
        // Given
        val jwt = start("CAPTCHA_BLOCKING").jwt()

        // When
        val response = submitCaptcha(jwt, 200)

        // Then
        assertThat(response.extract().path<String>("nextStep.id")).isEqualTo("done")
        val request = google.requests.single()
        assertThat(request.parent).isEqualTo("projects/test-project")
        assertThat(request.assessment.event.token).isEqualTo("browser-token")
        assertThat(request.assessment.event.siteKey).isEqualTo("test-site-key")
        assertThat(request.assessment.event.expectedAction).isEqualTo("ONBOARDING")
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE status = 'COMPLETED' AND input = '{}' " +
                    "AND (result ->> 'score')::numeric > 0.8",
            ),
        ).isEqualTo(1)
    }

    @ParameterizedTest
    @ValueSource(strings = ["invalid-token.json", "wrong-action.json", "low-score.json"])
    fun `stay on the step when the token fails the assessment, even with pass through`(googleResponse: String) {
        google.answerWith(googleResponse)

        assertChallengeFailed()
    }

    @Test
    fun `stay on the step when Google refuses the token as invalid, even with pass through`() {
        google.failWith(Status.INVALID_ARGUMENT)

        assertChallengeFailed()
    }

    @ParameterizedTest
    @EnumSource(
        Status.Code::class,
        names = ["UNAUTHENTICATED", "PERMISSION_DENIED", "NOT_FOUND", "RESOURCE_EXHAUSTED", "INTERNAL", "UNAVAILABLE"],
    )
    fun `block the user when the assessment cannot be made`(googleStatus: Status.Code) {
        google.failWith(googleStatus.toStatus())

        assertChallengeUnavailable()
    }

    @Test
    fun `block the user when Google does not answer in time`() {
        google.answerWith("passed.json", delayMillis = 3000)

        assertChallengeUnavailable()
    }

    @Test
    fun `let the user through on a technical error when the step allows it`() {
        google.failWith(Status.UNAVAILABLE)
        val jwt = start("CAPTCHA_PASS_THROUGH").jwt()

        val response = submitCaptcha(jwt, 200)

        assertThat(response.extract().path<String>("nextStep.id")).isEqualTo("done")
        assertThat(nextStepId(jwt)).isEqualTo("done")
        assertThat(
            dataSource.countRows("SELECT count(*) FROM step_submissions WHERE status = 'PASSED_THROUGH'"),
        ).isEqualTo(1)
    }

    @Test
    fun `number every attempt until one passes`() {
        google.answerWith("low-score.json")
        val jwt = start("CAPTCHA_BLOCKING").jwt()
        submitCaptcha(jwt, 400)
        google.answerWith("passed.json")

        submitCaptcha(jwt, 200)

        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE (submission_version = 1 AND status = 'FAILED') " +
                    "OR (submission_version = 2 AND status = 'COMPLETED')",
            ),
        ).isEqualTo(2)
    }

    @Test
    fun `not ask Google about input that does not match the step schema`() {
        val jwt = start("CAPTCHA_BLOCKING").jwt()

        val response = submit(jwt, "{}", 400)

        assertThat(response.errorCode()).isEqualTo("INVALID_INPUT")
        assertThat(google.requests).isEmpty()
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions")).isZero()
    }

    private fun assertChallengeFailed() {
        val jwt = start("CAPTCHA_PASS_THROUGH").jwt()

        val response = submitCaptcha(jwt, 400)

        assertThat(response.errorCode()).isEqualTo("CHALLENGE_FAILED")
        assertThat(nextStepId(jwt)).isEqualTo("captcha")
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions WHERE status = 'FAILED'"))
            .isEqualTo(1)
    }

    private fun assertChallengeUnavailable() {
        val jwt = start("CAPTCHA_BLOCKING").jwt()

        val response = submitCaptcha(jwt, 503)

        assertThat(response.errorCode()).isEqualTo("CHALLENGE_UNAVAILABLE")
        assertThat(nextStepId(jwt)).isEqualTo("captcha")
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions WHERE status = 'ERROR'"))
            .isEqualTo(1)
    }

    private fun start(flowType: String): ValidatableResponse = post("", """{"type": "$flowType"}""", 200)

    private fun submitCaptcha(
        jwt: String,
        expectedStatus: Int,
    ): ValidatableResponse = submit(jwt, """{"token": "browser-token"}""", expectedStatus)

    private fun submit(
        jwt: String,
        userInput: String,
        expectedStatus: Int,
    ): ValidatableResponse =
        post("/steps", """{"stepId": "captcha", "session": {"jwt": "$jwt"}, "userInput": $userInput}""", expectedStatus)

    private fun nextStepId(jwt: String): String =
        post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200).extract().path("nextStep.id")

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

    private fun ValidatableResponse.jwt(): String = extract().path("session.jwt")

    private fun ValidatableResponse.errorCode(): String = extract().path("error.code")
}
