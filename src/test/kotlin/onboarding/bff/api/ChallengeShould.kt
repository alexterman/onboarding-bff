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
        dataSource.insertFlow("challenge-on-later-step.json")
        dataSource.insertFlow("challenge-on-earlier-step.json")
        dataSource.insertFlow("challenge-on-first-step.json")
        dataSource.insertFlow("challenge-only-first-step.json")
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
        val jwt = startedOnboarding()

        // When
        val submitted = submitPhone(jwt, 200)
        val challengeId = submitted.challengeId()
        val initiated = initiate(jwt, challengeId, 200)

        // Then
        assertThat(submitted.extract().path<String>("step.id")).isEqualTo("phone")
        assertThat(submitted.extract().path<String>("action.type")).isEqualTo("INITIATE_CHALLENGE")
        assertThat(submitted.extract().path<List<String>>("action.challengeTypes")).containsExactly("CAPTCHA")
        assertThat(submitted.extract().path<Map<String, Any>>("action")).doesNotContainKey("schema")
        assertThat(initiated.extract().path<String>("step.id")).isEqualTo("phone")
        assertThat(initiated.extract().path<String>("action.challengeId")).isEqualTo(challengeId)
        assertThat(initiated.extract().path<String>("action.type")).isEqualTo("CONFIRM_CHALLENGE")
        assertThat(initiated.extract().path<Map<String, Any>>("action.data"))
            .containsEntry("siteKey", "test-site-key")
            .containsEntry("action", "ONBOARDING")
        assertThat(nextStepId(jwt)).isEqualTo("phone")
        assertThat(google.requests).isEmpty()

        val confirmed = confirm(jwt, challengeId, 200)

        assertThat(confirmed.extract().path<String>("step.type")).isEqualTo("COMPLETE_ONBOARDING")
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
        // Given
        google.answerWith("low-score.json")
        val jwt = startedOnboarding()
        val challengeId = submitPhone(jwt, 200).challengeId()

        // When
        val response = confirm(jwt, challengeId, 400)

        // Then
        assertThat(response.errorCode()).isEqualTo("CHALLENGE_FAILED")
        assertThat(nextStepId(jwt)).isEqualTo("phone")
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions WHERE status = 'PENDING'"))
            .isEqualTo(1)
    }

    @Test
    fun `refuse a challenge replaced by submitting the step again`() {
        // Given
        val jwt = startedOnboarding()
        val replacedChallengeId = submitPhone(jwt, 200).challengeId()
        submitPhone(jwt, 200)

        // When
        val initiated = initiate(jwt, replacedChallengeId, 404)
        val confirmed = confirm(jwt, replacedChallengeId, 404)

        // Then
        assertThat(initiated.errorCode()).isEqualTo("CHALLENGE_NOT_FOUND")
        assertThat(confirmed.errorCode()).isEqualTo("CHALLENGE_NOT_FOUND")
        assertThat(google.requests).isEmpty()
    }

    @Test
    fun `answer calls for a passed challenge with the current step, even once the onboarding is completed`() {
        // Given
        val jwt = startedOnboarding()
        val challengeId = submitPhone(jwt, 200).challengeId()
        confirm(jwt, challengeId, 200)

        // When
        val initiated = initiate(jwt, challengeId, 200)
        val confirmed = confirm(jwt, challengeId, 200)

        // Then
        assertThat(initiated.extract().path<String>("step.id")).isEqualTo("done")
        assertThat(confirmed.extract().path<String>("step.id")).isEqualTo("done")
        assertThat(google.requests).hasSize(1)
    }

    @Test
    fun `change nothing when the onboarding is completed while a challenge is being confirmed`() {
        // Given
        google.answerWith("passed.json", delayMillis = 1000)
        val jwt = startedOnboarding()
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
    fun `save nothing until the challenge of the first step is passed`() {
        // Given
        val started = post("", """{"type": "CHALLENGED_FIRST"}""", 200)
        val jwt = started.extract().path<String>("session.jwt")

        // When
        val submitted = submitFirst(jwt, """{"phone": "+37255512345"}""", 200)
        val challengeId = submitted.challengeId()
        val initiated = initiate(submitted.jwt(), challengeId, 200)

        // Then
        assertThat(started.extract().path<String>("step.id")).isEqualTo("phone")
        assertThat(submitted.extract().path<String>("action.type")).isEqualTo("INITIATE_CHALLENGE")
        assertThat(initiated.extract().path<String>("action.type")).isEqualTo("CONFIRM_CHALLENGE")
        assertThat(submitted.jwt().split(".")).hasSize(5)
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isZero()

        val confirmed = confirm(submitted.jwt(), challengeId, 200)

        assertThat(confirmed.extract().path<String>("step.type")).isEqualTo("COMPLETE_ONBOARDING")
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'phone' AND status = 'COMPLETED' " +
                    "AND input ->> 'phone' = '+37255512345' AND (result ->> 'score')::numeric > 0.8",
            ),
        ).isEqualTo(1)
    }

    @Test
    fun `save nothing when the challenge of the first step is not passed`() {
        // Given
        google.answerWith("low-score.json")
        val jwt = post("", """{"type": "CHALLENGED_FIRST"}""", 200).extract().path<String>("session.jwt")
        val submitted = submitFirst(jwt, "{}", 200)

        // When
        val response = confirm(submitted.jwt(), submitted.challengeId(), 400)

        // Then
        assertThat(response.errorCode()).isEqualTo("CHALLENGE_FAILED")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isZero()
    }

    @Test
    fun `use the input submitted last for the first step`() {
        // Given
        val jwt = post("", """{"type": "CHALLENGED_FIRST"}""", 200).extract().path<String>("session.jwt")
        submitFirst(jwt, """{"phone": "+37255511111"}""", 200)
        val resubmitted = submitFirst(jwt, """{"phone": "+37255522222"}""", 200)

        // When
        confirm(resubmitted.jwt(), resubmitted.challengeId(), 200)

        // Then
        assertThat(
            dataSource.countRows("SELECT count(*) FROM step_submissions WHERE input ->> 'phone' = '+37255522222'"),
        ).isEqualTo(1)
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions")).isEqualTo(1)
    }

    @Test
    fun `answer repeated calls for a passed challenge of the first step with the current step`() {
        // Given
        val jwt = post("", """{"type": "CHALLENGED_FIRST"}""", 200).extract().path<String>("session.jwt")
        val submitted = submitFirst(jwt, "{}", 200)
        val waitingJwt = submitted.jwt()
        val challengeId = submitted.challengeId()
        confirm(waitingJwt, challengeId, 200)

        // When
        val repeated = confirm(waitingJwt, challengeId, 200)
        val initiated = initiate(waitingJwt, challengeId, 200)

        // Then
        assertThat(repeated.extract().path<String>("step.id")).isEqualTo("done")
        assertThat(initiated.extract().path<String>("step.id")).isEqualTo("done")
        assertThat(google.requests).hasSize(1)
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isEqualTo(1)
    }

    @Test
    fun `refuse the challenge of a first step submitted twice once the other one created the onboarding`() {
        // Given
        val jwt = post("", """{"type": "CHALLENGED_FIRST"}""", 200).extract().path<String>("session.jwt")
        val first = submitFirst(jwt, "{}", 200)
        val second = submitFirst(jwt, "{}", 200)
        confirm(first.jwt(), first.challengeId(), 200)

        // When
        val initiated = initiate(second.jwt(), second.challengeId(), 404)
        val confirmed = confirm(second.jwt(), second.challengeId(), 404)

        // Then
        assertThat(initiated.errorCode()).isEqualTo("CHALLENGE_NOT_FOUND")
        assertThat(confirmed.errorCode()).isEqualTo("CHALLENGE_NOT_FOUND")
        assertThat(google.requests).hasSize(1)
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isEqualTo(1)
    }

    @Test
    fun `refuse a first step input that is too large to wait in the session`() {
        // Given
        val jwt = post("", """{"type": "CHALLENGED_FIRST"}""", 200).extract().path<String>("session.jwt")
        val tooLarge = "a".repeat(4096)

        // When
        val response = submitFirst(jwt, """{"phone": "$tooLarge"}""", 400)

        // Then
        assertThat(response.errorCode()).isEqualTo("INVALID_REQUEST")
    }

    @Test
    fun `ask for a challenge alone when the first step has no input`() {
        // Given
        val started = post("", """{"type": "CHALLENGE_ONLY"}""", 200)
        val jwt = started.extract().path<String>("session.jwt")

        // When
        val withInput = submitFirst(jwt, """{"a": 1}""", 400, stepId = "human")
        val submitted = submitFirst(jwt, "{}", 200, stepId = "human")

        // Then
        assertThat(started.extract().path<Map<String, Any>>("action")).doesNotContainKey("schema")
        assertThat(withInput.errorCode()).isEqualTo("INVALID_INPUT")
        assertThat(submitted.extract().path<String>("action.type")).isEqualTo("INITIATE_CHALLENGE")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isZero()
    }

    @Test
    fun `present a pending challenge of a later step again as the same step, without calling the provider`() {
        // Given
        val jwt = startedOnboarding()
        val submitted = submitPhone(jwt, 200)

        // When
        val resumed = post("/next-step", """{"session": {"jwt": "${submitted.jwt()}"}}""", 200)

        // Then
        assertThat(resumed.extract().path<String>("step.id")).isEqualTo("phone")
        assertThat(resumed.extract().path<String>("action.type")).isEqualTo("INITIATE_CHALLENGE")
        assertThat(resumed.extract().path<String>("action.challengeId")).isEqualTo(submitted.challengeId())
        assertThat(resumed.extract().path<List<String>>("action.challengeTypes")).containsExactly("CAPTCHA")
        assertThat(resumed.extract().path<Map<String, Any>>("action")).doesNotContainKey("schema")
        assertThat(google.requests).isEmpty()
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE status = 'PENDING' AND challenge_id = '${submitted.challengeId()}'",
            ),
        ).isEqualTo(1)
    }

    @Test
    fun `present the pending challenge of an earlier step that was submitted again, not the later step`() {
        // Given
        val jwt = post("", """{"type": "CHALLENGED_EARLIER"}""", 200).extract().path<String>("session.jwt")
        submitFirst(jwt, "{}", 200, stepId = "welcome")
        val firstChallengeId = submitFirst(jwt, "{}", 200, stepId = "phone").challengeId()
        confirm(jwt, firstChallengeId, 200)
        val resubmitted = submitFirst(jwt, "{}", 200, stepId = "phone")

        // When
        val resumed = post("/next-step", """{"session": {"jwt": "${resubmitted.jwt()}"}}""", 200)

        // Then
        assertThat(resumed.extract().path<String>("step.id")).isEqualTo("phone")
        assertThat(resumed.extract().path<String>("action.type")).isEqualTo("INITIATE_CHALLENGE")
        assertThat(resumed.extract().path<String>("action.challengeId")).isEqualTo(resubmitted.challengeId())
        assertThat(resubmitted.challengeId()).isNotEqualTo(firstChallengeId)
        assertThat(google.requests).hasSize(1)
        assertThat(
            dataSource.countRows("SELECT count(*) FROM step_submissions WHERE status = 'PENDING'"),
        ).isEqualTo(1)
    }

    @Test
    fun `present a pending challenge of the first step again from the session, saving nothing`() {
        // Given
        val jwt = post("", """{"type": "CHALLENGED_FIRST"}""", 200).extract().path<String>("session.jwt")
        val submitted = submitFirst(jwt, """{"phone": "+37255512345"}""", 200)

        // When
        val resumed = post("/next-step", """{"session": {"jwt": "${submitted.jwt()}"}}""", 200)

        // Then
        assertThat(resumed.extract().path<String>("step.id")).isEqualTo("phone")
        assertThat(resumed.extract().path<String>("action.type")).isEqualTo("INITIATE_CHALLENGE")
        assertThat(resumed.extract().path<String>("action.challengeId")).isEqualTo(submitted.challengeId())
        assertThat(resumed.extract().path<Map<String, Any>>("action")).doesNotContainKey("schema")
        assertThat(google.requests).isEmpty()
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isZero()
    }

    private fun awaitAssessmentRequest() {
        val deadline = Instant.now().plusSeconds(5)
        while (google.requests.isEmpty() && Instant.now().isBefore(deadline)) Thread.sleep(10)
        assertThat(google.requests).isNotEmpty()
    }

    private fun startedOnboarding(): String {
        val jwt = post("", """{"type": "CHALLENGED"}""", 200).extract().path<String>("session.jwt")
        submitFirst(jwt, "{}", 200, stepId = "address")

        return jwt
    }

    private fun submitPhone(
        jwt: String,
        expectedStatus: Int,
    ): ValidatableResponse = submitFirst(jwt, "{}", expectedStatus, stepId = "phone")

    private fun submitFirst(
        jwt: String,
        userInput: String,
        expectedStatus: Int,
        stepId: String = "phone",
    ): ValidatableResponse =
        post("/steps", """{"stepId": "$stepId", "session": {"jwt": "$jwt"}, "userInput": $userInput}""", expectedStatus)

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
        post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200).extract().path("step.id")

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

    private fun ValidatableResponse.challengeId(): String = extract().path("action.challengeId")

    private fun ValidatableResponse.errorCode(): String = extract().path("error.code")
}
