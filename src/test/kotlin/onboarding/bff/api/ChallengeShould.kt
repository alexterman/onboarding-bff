package onboarding.bff.api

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
import java.time.Instant
import java.util.concurrent.CompletableFuture

@QuarkusTest
@QuarkusTestResource(RestAssuredTestResource::class)
@QuarkusTestResource(PostgresTestResource::class)
@QuarkusTestResource(RecaptchaTestResource::class)
@TestHTTPEndpoint(OnboardingsResource::class)
class ChallengeShould {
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
        dataSource.insertFlow("challenge-on-input-step.json")
        dataSource.insertFlow("two-challenge-options.json")
        dataSource.insertFlow("challenge-on-start-step.json")
    }

    @AfterEach
    fun cleanUp() {
        dataSource.runSql("DELETE FROM onboardings")
        dataSource.runSql("DELETE FROM flow_definitions")
        flowCache.invalidateAll().await().indefinitely()
        newestFlowCache.invalidateAll().await().indefinitely()
    }

    @Test
    fun `complete a step only after its challenge is initiated and passed`() {
        // Given
        val jwt = start("CHALLENGED")

        // When
        val submitted = submitPhone(jwt, 200)
        val challengeId = submitted.challengeId()
        val initiated = initiate(jwt, challengeId, 200)

        // Then
        assertThat(submitted.extract().path<String>("nextStep.next")).isEqualTo("INITIATE")
        assertThat(submitted.extract().path<List<String>>("nextStep.challengeTypes")).containsExactly("CAPTCHA")
        assertThat(initiated.extract().path<String>("nextStep.next")).isEqualTo("CONFIRM")
        assertThat(initiated.extract().path<Map<String, Any>>("nextStep.data"))
            .containsEntry("siteKey", "test-site-key")
            .containsEntry("action", "ONBOARDING")
        assertThat(nextStepId(jwt)).isEqualTo("phone")
        assertThat(google.requests).isEmpty()

        val confirmed = confirm(jwt, challengeId, 200)

        assertThat(confirmed.extract().path<String>("nextStep.type")).isEqualTo("COMPLETE_ONBOARDING")
        assertThat(
            google.requests
                .single()
                .assessment.event.token,
        ).isEqualTo("browser-token")
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions s JOIN onboardings o ON o.id = s.onboarding_id " +
                    "WHERE o.status = 'COMPLETED' AND s.step_id = 'phone' AND s.status = 'COMPLETED' " +
                    "AND (s.result ->> 'score')::numeric > 0.8",
            ),
        ).isEqualTo(1)
    }

    @Test
    fun `keep the step pending when the challenge is not passed`() {
        google.answerWith("low-score.json")
        val jwt = start("CHALLENGED")
        val challengeId = submitPhone(jwt, 200).challengeId()

        val response = confirm(jwt, challengeId, 400)

        assertThat(response.errorCode()).isEqualTo("CHALLENGE_FAILED")
        assertThat(nextStepId(jwt)).isEqualTo("phone")
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions WHERE status = 'PENDING'"))
            .isEqualTo(1)
    }

    @Test
    fun `refuse a challenge replaced by submitting the step again`() {
        val jwt = start("CHALLENGED")
        val replacedChallengeId = submitPhone(jwt, 200).challengeId()
        submitPhone(jwt, 200)

        val initiated = initiate(jwt, replacedChallengeId, 404)
        val confirmed = confirm(jwt, replacedChallengeId, 404)

        assertThat(initiated.errorCode()).isEqualTo("CHALLENGE_NOT_FOUND")
        assertThat(confirmed.errorCode()).isEqualTo("CHALLENGE_NOT_FOUND")
        assertThat(google.requests).isEmpty()
    }

    @Test
    fun `answer calls for a passed challenge with the current step, even once the onboarding is completed`() {
        val jwt = start("CHALLENGED")
        val challengeId = submitPhone(jwt, 200).challengeId()
        confirm(jwt, challengeId, 200)

        val initiated = initiate(jwt, challengeId, 200)
        val confirmed = confirm(jwt, challengeId, 200)

        assertThat(initiated.extract().path<String>("nextStep.id")).isEqualTo("done")
        assertThat(confirmed.extract().path<String>("nextStep.id")).isEqualTo("done")
        assertThat(google.requests).hasSize(1)
    }

    @Test
    fun `change nothing when the onboarding is completed while a challenge is being confirmed`() {
        // Given
        google.answerWith("passed.json", delayMillis = 1000)
        val jwt = start("CHALLENGED")
        val challengeId = submitPhone(jwt, 200).challengeId()
        val confirmation = CompletableFuture.supplyAsync { confirm(jwt, challengeId, 409) }
        awaitAssessmentRequest()

        // When
        dataSource.runSql("UPDATE onboardings SET status = 'COMPLETED'")

        // Then
        assertThat(confirmation.join().errorCode()).isEqualTo("STEP_NOT_ALLOWED")
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions WHERE status = 'PENDING'"))
            .isEqualTo(1)
    }

    @Test
    fun `save nothing until the challenge on START is passed`() {
        // Given
        val started = post("", """{"type": "CHALLENGED_START"}""", 200)
        val jwt = started.extract().path<String>("session.jwt")
        val challengeId = started.challengeId()

        // When
        val initiated = initiate(jwt, challengeId, 200)

        // Then
        assertThat(started.extract().path<String>("nextStep.type")).isEqualTo("START")
        assertThat(started.extract().path<String>("nextStep.next")).isEqualTo("INITIATE")
        assertThat(initiated.extract().path<String>("nextStep.next")).isEqualTo("CONFIRM")
        assertThat(jwt.split(".")).hasSize(5)
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isZero()

        val confirmed = confirm(jwt, challengeId, 200)

        assertThat(confirmed.extract().path<String>("nextStep.id")).isEqualTo("phone")
        submit(confirmed.extract().path("session.jwt"), "phone", 200)
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'begin' AND status = 'COMPLETED' " +
                    "AND (result ->> 'score')::numeric > 0.8",
            ),
        ).isEqualTo(1)
    }

    @Test
    fun `save nothing when the challenge on START is not passed`() {
        google.answerWith("low-score.json")
        val started = post("", """{"type": "CHALLENGED_START"}""", 200)

        val response = confirm(started.extract().path("session.jwt"), started.challengeId(), 400)

        assertThat(response.errorCode()).isEqualTo("CHALLENGE_FAILED")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isZero()
    }

    @Test
    fun `answer repeated calls for a passed START challenge with the current step`() {
        // Given
        val started = post("", """{"type": "CHALLENGED_START"}""", 200)
        val jwt = started.extract().path<String>("session.jwt")
        val challengeId = started.challengeId()
        confirm(jwt, challengeId, 200)

        // When
        val repeated = confirm(jwt, challengeId, 200)
        val initiated = initiate(jwt, challengeId, 200)

        // Then
        assertThat(repeated.extract().path<String>("nextStep.id")).isEqualTo("phone")
        assertThat(initiated.extract().path<String>("nextStep.id")).isEqualTo("phone")
        assertThat(google.requests).hasSize(1)
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isEqualTo(1)
    }

    @Test
    fun `answer not implemented for a step offering more than one challenge`() {
        val jwt = start("TWO_OPTIONS")

        submitPhone(jwt, 501)

        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions WHERE step_id = 'phone'")).isZero()
    }

    private fun awaitAssessmentRequest() {
        val deadline = Instant.now().plusSeconds(5)
        while (google.requests.isEmpty() && Instant.now().isBefore(deadline)) Thread.sleep(10)
        assertThat(google.requests).isNotEmpty()
    }

    private fun start(flowType: String): String =
        post("", """{"type": "$flowType"}""", 200).extract().path("session.jwt")

    private fun submitPhone(
        jwt: String,
        expectedStatus: Int,
    ): ValidatableResponse = submit(jwt, "phone", expectedStatus)

    private fun submit(
        jwt: String,
        stepId: String,
        expectedStatus: Int,
    ): ValidatableResponse =
        post("/steps", """{"stepId": "$stepId", "session": {"jwt": "$jwt"}, "userInput": {}}""", expectedStatus)

    private fun initiate(
        jwt: String,
        challengeId: String,
        expectedStatus: Int,
    ): ValidatableResponse =
        post(
            "/challenges/initiate",
            """{"session": {"jwt": "$jwt"}, "challengeId": "$challengeId", "challengeType": "CAPTCHA"}""",
            expectedStatus,
        )

    private fun confirm(
        jwt: String,
        challengeId: String,
        expectedStatus: Int,
    ): ValidatableResponse =
        post(
            "/challenges/confirm",
            """{"session": {"jwt": "$jwt"}, "challengeId": "$challengeId", "data": {"token": "browser-token"}}""",
            expectedStatus,
        )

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

    private fun ValidatableResponse.challengeId(): String = extract().path("nextStep.challengeId")

    private fun ValidatableResponse.errorCode(): String = extract().path("error.code")
}
