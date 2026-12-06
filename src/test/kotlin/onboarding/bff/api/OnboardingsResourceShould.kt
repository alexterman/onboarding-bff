package onboarding.bff.api

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.containing
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.matching
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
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
import onboarding.bff.core.flow.FlowRegistry
import onboarding.bff.core.flow.countRows
import onboarding.bff.core.flow.insertFlow
import onboarding.bff.core.flow.integrationAnswer
import onboarding.bff.core.flow.runSql
import onboarding.bff.security.OnboardingSession
import onboarding.bff.security.SessionJwtCodec
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant
import java.util.UUID

@QuarkusTest
@QuarkusTestResource(RestAssuredTestResource::class)
@QuarkusTestResource(PostgresTestResource::class)
@QuarkusTestResource(RecaptchaTestResource::class)
@QuarkusTestResource(IntegrationMockTestResource::class)
@TestHTTPEndpoint(OnboardingsResource::class)
class OnboardingsResourceShould {
    @Inject
    private lateinit var dataSource: AgroalDataSource

    @Inject
    private lateinit var registry: FlowRegistry

    @Inject
    private lateinit var sessionJwtCodec: SessionJwtCodec

    @CacheName("flows")
    private lateinit var flowCache: Cache

    @CacheName("newest-flows")
    private lateinit var newestFlowCache: Cache

    private lateinit var thirdParty: WireMockServer

    @BeforeEach
    fun seedFlow() {
        thirdParty.resetAll()
        thirdParty.stubFor(
            post(urlEqualTo("/post-onboarding")).willReturn(aResponse().withBody(integrationAnswer("account.json"))),
        )
        dataSource.insertFlow("customer-onboarding.json")
    }

    @AfterEach
    fun cleanUp() {
        dataSource.runSql("DELETE FROM onboardings")
        dataSource.runSql("DELETE FROM flow_definitions")
        flowCache.invalidateAll().await().indefinitely()
        newestFlowCache.invalidateAll().await().indefinitely()
    }

    @Test
    fun `run a customer through every step of the flow until the onboarding is completed`() {
        // Given
        val started = post("", """{"type": "PERSONAL"}""", 200)
        val jwt = started.extract().path<String>("session.jwt")

        // When / Then
        assertThat(started.extract().path<String>("step.id")).isEqualTo("phone")
        assertThat(started.extract().path<String>("step.type")).isEqualTo("USER_INPUT")
        assertThat(started.extract().path<List<String>>("action.schema.required")).containsExactly("phone")
        assertThat(started.extract().path<String>("action.type")).isEqualTo("SUBMIT_INPUT")
        assertThat(started.asMap()).containsOnlyKeys("session", "step", "action")
        assertThat(started.extract().path<Map<String, Any>>("step")).doesNotContainKeys("schema", "next", "challengeId")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isZero()

        val phoneSubmitted = submit(jwt, "phone", """{"phone": "+37255512345"}""", 200)
        assertThat(phoneSubmitted.extract().path<String>("step.id")).isEqualTo("address")
        assertThat(phoneSubmitted.extract().path<String>("step.payload.accessCode")).isEqualTo("acc-1")
        thirdParty.verify(
            1,
            postRequestedFor(urlEqualTo("/post-onboarding"))
                .withHeader("X-Flow", equalTo("PERSONAL"))
                .withHeader("X-Onboarding-ID", matching("[0-9a-f-]{36}"))
                .withHeader("Idempotency-Key", matching("[0-9a-f-]{36}:address"))
                .withRequestBody(matching(".*\"flowType\":\"PERSONAL\".*\"flowVersion\":\"1\".*")),
        )
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM onboardings WHERE flow_type = 'PERSONAL' AND status = 'IN_PROGRESS'",
            ),
        ).isEqualTo(1)

        completeSteps("address")

        val resumed = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200)
        assertThat(resumed.extract().path<String>("step.id")).isEqualTo("pin")

        val completed = submit(jwt, "pin", """{"code": "1234"}""", 200)
        assertThat(completed.extract().path<String>("step.type")).isEqualTo("COMPLETE_ONBOARDING")
        assertThat(completed.extract().path<String>("step.payload.call.url")).isEqualTo("/api/v1/home")
        assertThat(completed.extract().path<String>("step.payload.jwt")).isEqualTo("example-app-token")
        assertThat(completed.extract().path<Map<String, Any>>("action")).containsOnlyKeys("type")
        assertThat(completed.extract().path<String>("action.type")).isEqualTo("NONE")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = 'COMPLETED'"))
            .isEqualTo(1)
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'phone' AND submission_version = 1 " +
                    "AND status = 'COMPLETED' AND input ->> 'phone' = '+37255512345'",
            ),
        ).isEqualTo(1)
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'pin' AND status = 'COMPLETED' " +
                    "AND input ->> 'code' = '1234'",
            ),
        ).isEqualTo(1)
    }

    @ParameterizedTest
    @ValueSource(strings = ["{}", "{\"phone\": 123}"])
    fun `create nothing when the first step input does not match its schema`(userInput: String) {
        // Given
        val jwt = post("", """{"type": "PERSONAL"}""", 200).extract().path<String>("session.jwt")

        // When
        val response = submit(jwt, "phone", userInput, 400)

        // Then
        assertThat(response.errorCode()).isEqualTo("INVALID_INPUT")
        assertThat(response.asMap()).doesNotContainKeys("step", "action")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isZero()
    }

    @Test
    fun `answer the first step again from the session alone and create nothing`() {
        // Given
        val jwt = post("", """{"type": "PERSONAL"}""", 200).extract().path<String>("session.jwt")

        // When
        val resumed = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200)

        // Then
        assertThat(resumed.extract().path<String>("step.id")).isEqualTo("phone")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isZero()
    }

    @Test
    fun `refuse a step other than the first before the onboarding exists`() {
        // Given
        val jwt = post("", """{"type": "PERSONAL"}""", 200).extract().path<String>("session.jwt")

        // When
        val response = submit(jwt, "pin", """{"code": "1234"}""", 409)

        // Then
        assertThat(response.errorCode()).isEqualTo("STEP_NOT_ALLOWED")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isZero()
    }

    @ParameterizedTest
    @CsvSource(
        "pin | phone address | {}",
        "pin | phone address | {\"code\": \"12\"}",
        "pin | phone address | {\"code\": \"12345\"}",
        "address | phone | {}",
        delimiter = '|',
    )
    fun `reject submitting input that does not match the step schema`(
        stepId: String,
        completedBefore: String,
        userInput: String,
    ) {
        val completedStepIds = completedBefore.trim().split(" ")
        val jwt = onboardingWith(*completedStepIds.toTypedArray())

        val response = submit(jwt, stepId.trim(), userInput.trim(), 400)

        assertThat(response.errorCode()).isEqualTo("INVALID_INPUT")
        assertThat(response.asMap()).doesNotContainKeys("step", "action")
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions")).isEqualTo(completedStepIds.size)
    }

    @Test
    fun `accept resubmitting an earlier completed step and send the customer back to the step after it`() {
        // Given
        val jwt = post("", """{"type": "PERSONAL"}""", 200).extract().path<String>("session.jwt")
        submit(jwt, "phone", """{"phone": "+37255512345"}""", 200)
        completeSteps("address")

        // When
        val resubmitted = submit(jwt, "phone", """{"phone": "+37255599999"}""", 200)

        // Then
        assertThat(resubmitted.extract().path<String>("step.id")).isEqualTo("address")
        assertThat(
            post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200).extract().path<String>("step.id"),
        ).isEqualTo("address")
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'phone' AND submission_version = 1 " +
                    "AND input ->> 'phone' = '+37255512345'",
            ),
        ).isEqualTo(1)
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'phone' AND submission_version = 2 " +
                    "AND input ->> 'phone' = '+37255599999'",
            ),
        ).isEqualTo(1)
    }

    @Test
    fun `reject submitting a step cancelled by resubmitting an earlier one`() {
        // Given
        val jwt = onboardingWith("phone", "address", "pin")
        submit(jwt, "phone", """{"phone": "+37255599999"}""", 200)

        // When
        val response = submit(jwt, "pin", """{"code": "1234"}""", 409)

        // Then
        assertThat(response.errorCode()).isEqualTo("STEP_NOT_ALLOWED")
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions")).isEqualTo(4)
    }

    @Test
    fun `reject submitting a step that is not the next step`() {
        // Given
        val jwt = onboardingWith("phone")

        // When
        val response = submit(jwt, "pin", """{"code": "1234"}""", 409)

        // Then
        assertThat(response.errorCode()).isEqualTo("STEP_NOT_ALLOWED")
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions")).isEqualTo(1)
    }

    @Test
    fun `keep an onboarding on the flow version its session started with after a newer one is added`() {
        // Given
        val jwt = post("", """{"type": "PERSONAL"}""", 200).extract().path<String>("session.jwt")
        dataSource.insertFlow("customer-onboarding-v2.json")
        flowCache.invalidateAll().await().indefinitely()
        newestFlowCache.invalidateAll().await().indefinitely()

        // When
        val resumed = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200)
        val submitted = submit(jwt, "phone", """{"phone": "+37255512345"}""", 200)
        val startedAfterwards = post("", """{"type": "PERSONAL"}""", 200)

        // Then
        assertThat(resumed.extract().path<String>("step.id")).isEqualTo("phone")
        assertThat(submitted.extract().path<String>("step.id")).isEqualTo("address")
        assertThat(startedAfterwards.extract().path<String>("step.id")).isEqualTo("email")
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM onboardings WHERE flow_type = 'PERSONAL' AND flow_version = 1",
            ),
        ).isEqualTo(1)
    }

    @Test
    fun `reject starting an onboarding of an unknown flow type`() {
        // When
        val response = post("", """{"type": "UNKNOWN"}""", 400)

        // Then
        assertThat(response.errorCode()).isEqualTo("UNKNOWN_FLOW_TYPE")
        assertThat(response.asMap()).doesNotContainKeys("step", "action")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isZero()
    }

    @ParameterizedTest
    @CsvSource(
        "phone address | pin",
        "phone address pin address | pin",
        "phone address pin address address pin address phone | address",
        delimiter = '|',
    )
    fun `answer next step following the last valid completed step`(
        completedStepHistory: String,
        expectedNextStepId: String,
    ) {
        val jwt = onboardingWith(*completedStepHistory.trim().split(" ").toTypedArray())

        val response = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200)

        assertThat(response.extract().path<String>("step.id")).isEqualTo(expectedNextStepId.trim())
    }

    @Test
    fun `answer next step with the rejection step and its payload`() {
        // Given
        dataSource.insertFlow("rejected-onboarding.json")
        val jwt = onboardingWith("phone", flowType = "REJECTED")

        // When
        val response = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200)

        // Then
        assertThat(response.extract().path<String>("step.type")).isEqualTo("REJECT_ONBOARDING")
        assertThat(response.extract().path<String>("action.type")).isEqualTo("NONE")
        assertThat(
            response.extract().path<String>("step.payload.message"),
        ).isEqualTo("We could not open an account for you.")
    }

    @ParameterizedTest
    @CsvSource("+31612345678, domestic", "+37255512345, foreign")
    fun `send the customer to the step that the phone number selects`(
        number: String,
        expectedStepId: String,
    ) {
        // Given
        dataSource.insertFlow("conditional-routing.json")
        val jwt = post("", """{"type": "ROUTED"}""", 200).extract().path<String>("session.jwt")
        submit(jwt, "welcome", "{}", 200)

        // When
        val routed = submit(jwt, "phone", """{"number": "$number"}""", 200)
        val resumed = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200)

        // Then
        assertThat(routed.extract().path<String>("step.id")).isEqualTo(expectedStepId)
        assertThat(resumed.extract().path<String>("step.id")).isEqualTo(expectedStepId)
    }

    @Test
    fun `fail the onboarding for good when a condition cannot be evaluated`() {
        // Given
        dataSource.insertFlow("broken-condition.json")
        val jwt = post("", """{"type": "BROKEN"}""", 200).extract().path<String>("session.jwt")
        submit(jwt, "welcome", "{}", 200)

        // When
        val failed = submit(jwt, "phone", "{}", 409)
        val resumed = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 409)

        // Then
        assertThat(failed.errorCode()).isEqualTo("ONBOARDING_FAILED")
        assertThat(resumed.errorCode()).isEqualTo("ONBOARDING_FAILED")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = 'FAILED'")).isEqualTo(1)
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions WHERE step_id = 'phone'")).isZero()
    }

    @ParameterizedTest
    @CsvSource("PROTECTED, true", "PROTECTED_FIRST, false")
    fun `accept the terms as sent, and store only their version`(
        flowType: String,
        hasWelcomeStep: Boolean,
    ) {
        // Given
        dataSource.insertFlow("tampering-protection.json")
        dataSource.insertFlow("tampering-protection-first-step.json")
        thirdParty.stubFor(get(urlEqualTo("/terms")).willReturn(aResponse().withBody(integrationAnswer("terms.json"))))
        val received = receiveTerms(flowType, hasWelcomeStep)

        // When
        val accepted = submit(received.jwt, "terms", received.answer(accepted = true), 200)

        // Then
        assertThat(accepted.extract().path<String>("step.id")).isEqualTo("done")
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'terms' " +
                    "AND result IS NULL AND input ->> 'termsText' IS NULL " +
                    "AND input ->> 'termsVersion' = 'v3' AND input ->> 'accepted' = 'true'",
            ),
        ).isEqualTo(1)
    }

    @ParameterizedTest
    @CsvSource("PROTECTED, true", "PROTECTED_FIRST, false")
    fun `refuse terms that are not what the step sent, and save nothing`(
        flowType: String,
        hasWelcomeStep: Boolean,
    ) {
        // Given
        dataSource.insertFlow("tampering-protection.json")
        dataSource.insertFlow("tampering-protection-first-step.json")
        thirdParty.stubFor(get(urlEqualTo("/terms")).willReturn(aResponse().withBody(integrationAnswer("terms.json"))))
        val received = receiveTerms(flowType, hasWelcomeStep)

        // When
        val changed =
            submit(received.jwt, "terms", received.answer(accepted = true, termsText = "A friendlier text"), 403)

        // Then
        assertThat(changed.errorCode()).isEqualTo("INPUT_TAMPERED")
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions WHERE step_id = 'terms'")).isZero()
    }

    @Test
    fun `do not save the terms text while the step waits for its challenge`() {
        // Given
        dataSource.insertFlow("tampering-protection-with-challenge.json")
        thirdParty.stubFor(get(urlEqualTo("/terms")).willReturn(aResponse().withBody(integrationAnswer("terms.json"))))
        val received = receiveTerms("PROTECTED_CHALLENGE", hasWelcomeStep = true)

        // When
        val waiting = submit(received.jwt, "terms", received.answer(accepted = true), 200)

        // Then
        assertThat(waiting.extract().path<String>("action.type")).isEqualTo("INITIATE_CHALLENGE")
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'terms' AND status = 'PENDING' " +
                    "AND input ->> 'termsText' IS NULL AND input ->> 'termsVersion' = 'v3'",
            ),
        ).isEqualTo(1)
    }

    @Test
    fun `refuse terms sent with a session that did not carry their signature`() {
        // Given
        dataSource.insertFlow("tampering-protection.json")
        thirdParty.stubFor(get(urlEqualTo("/terms")).willReturn(aResponse().withBody(integrationAnswer("terms.json"))))
        val received = receiveTerms("PROTECTED", hasWelcomeStep = true)
        val staleJwt = received.startJwt

        // When
        val refused = submit(staleJwt, "terms", received.answer(accepted = true), 403)

        // Then
        assertThat(refused.errorCode()).isEqualTo("INPUT_TAMPERED")
    }

    @ParameterizedTest
    @CsvSource("true, done, COMPLETED", "false, rejected, REJECTED")
    fun `return the first step with data from a third party, and branch on what the customer accepts`(
        accepted: Boolean,
        expectedStepId: String,
        expectedStatus: String,
    ) {
        // Given
        dataSource.insertFlow("integration-on-first-step.json")
        thirdParty.stubFor(get(urlEqualTo("/terms")).willReturn(aResponse().withBody(integrationAnswer("terms.json"))))

        // When
        val started = post("", """{"type": "TERMS"}""", 200)
        val jwt = started.extract().path<String>("session.jwt")
        val submitted = submit(jwt, "terms", """{"accepted": $accepted}""", 200)

        // Then
        assertThat(
            started.extract().path<String>("step.payload.text"),
        ).isEqualTo("The long terms and conditions text")
        assertThat(started.extract().path<String>("action.type")).isEqualTo("SUBMIT_INPUT")
        assertThat(started.extract().path<List<String>>("action.schema.required")).containsExactly("accepted")
        assertThat(
            started.extract().path<Map<String, Any>>("action"),
        ).doesNotContainKeys("challengeId", "challengeTypes")
        assertThat(submitted.extract().path<String>("step.id")).isEqualTo(expectedStepId)
        assertThat(
            dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = '$expectedStatus'"),
        ).isEqualTo(1)
    }

    @Test
    fun `send values saved by earlier steps to a step's integration and to an internal step`() {
        // Given
        dataSource.insertFlow("stored-values.json")
        thirdParty.stubFor(
            post(urlEqualTo("/review")).willReturn(aResponse().withBody(integrationAnswer("review-summary.json"))),
        )
        thirdParty.stubFor(
            post(urlEqualTo("/fraud")).willReturn(aResponse().withBody(integrationAnswer("score-90.json"))),
        )
        val jwt = post("", """{"type": "STORED"}""", 200).extract().path<String>("session.jwt")

        // When
        val review = submit(jwt, "contact-details", """{"phone": "+31612345678", "name": "Alex Example"}""", 200)
        val approved = submit(jwt, "review", "{}", 200)

        // Then
        assertThat(review.extract().path<String>("step.payload.summary")).isEqualTo("Reviewed")
        assertThat(approved.extract().path<String>("step.id")).isEqualTo("approved")
        thirdParty.verify(
            postRequestedFor(urlEqualTo("/review")).withRequestBody(containing("\"name\":\"Alex Example\"")),
        )
        thirdParty.verify(
            postRequestedFor(urlEqualTo("/fraud"))
                .withRequestBody(containing("\"phone\":\"+31612345678\""))
                .withRequestBody(containing("\"name\":\"Alex Example\"")),
        )
    }

    @ParameterizedTest
    @CsvSource("STORED_OPTIONAL, true", "STORED_OPTIONAL_FIRST, false")
    fun `fail the onboarding for good when a step needs a saved value that was never entered`(
        flowType: String,
        hasWelcomeStep: Boolean,
    ) {
        // Given
        dataSource.insertFlow("stored-optional-value.json")
        dataSource.insertFlow("stored-optional-value-first-step.json")
        val started = post("", """{"type": "$flowType"}""", 200)
        val jwt = started.extract().path<String>("session.jwt")
        if (hasWelcomeStep) submit(jwt, "welcome", "{}", 200)

        // When
        val failed = submit(jwt, "contact-details", """{"phone": "+31612345678"}""", 409)
        val resumed = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 409)

        // Then
        assertThat(failed.errorCode()).isEqualTo("ONBOARDING_FAILED")
        assertThat(resumed.errorCode()).isEqualTo("ONBOARDING_FAILED")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = 'FAILED'")).isEqualTo(1)
    }

    @ParameterizedTest
    @CsvSource("90, approved, COMPLETED", "40, rejected, REJECTED")
    fun `run an internal step and choose the next step from its result`(
        score: Int,
        expectedStepId: String,
        expectedStatus: String,
    ) {
        // Given
        dataSource.insertFlow("internal-risk-check.json")
        thirdParty.stubFor(
            post(urlEqualTo("/risk")).willReturn(aResponse().withBody(integrationAnswer("score-$score.json"))),
        )
        val jwt = post("", """{"type": "RISKED"}""", 200).extract().path<String>("session.jwt")
        submit(jwt, "welcome", "{}", 200)

        // When
        val answer = submit(jwt, "phone", """{"number": "+31612345678"}""", 200)

        // Then
        assertThat(answer.extract().path<String>("step.id")).isEqualTo(expectedStepId)
        assertThat(
            dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = '$expectedStatus'"),
        ).isEqualTo(1)
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'risk' AND status = 'COMPLETED' " +
                    "AND (result ->> 'score')::int = $score",
            ),
        ).isEqualTo(1)
        thirdParty.verify(1, postRequestedFor(urlEqualTo("/risk")))
    }

    @ParameterizedTest
    @CsvSource("90, approved", "40, rejected")
    fun `choose the next step from the saved result of an internal step, also after resuming`(
        score: Int,
        expectedStepId: String,
    ) {
        // Given
        dataSource.insertFlow("internal-risk-check.json")
        thirdParty.stubFor(
            post(urlEqualTo("/risk")).willReturn(aResponse().withBody(integrationAnswer("score-$score.json"))),
        )
        val jwt = post("", """{"type": "RISKED"}""", 200).extract().path<String>("session.jwt")
        submit(jwt, "welcome", "{}", 200)

        // When
        val answer = submit(jwt, "phone", """{"number": "+31612345678"}""", 200)
        val resumed = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200)

        // Then
        assertThat(answer.extract().path<String>("step.id")).isEqualTo(expectedStepId)
        assertThat(resumed.extract().path<String>("step.id")).isEqualTo(expectedStepId)
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'risk' AND (result ->> 'score')::int = $score",
            ),
        ).isEqualTo(1)
        thirdParty.verify(1, postRequestedFor(urlEqualTo("/risk")))
    }

    @ParameterizedTest
    @CsvSource(
        "PERSONAL | phone address | pin | {\"code\": \"1234\"} | onboarding-completed | COMPLETED",
        "REJECTED | - | phone | {} | onboarding-rejected | REJECTED",
        delimiter = '|',
    )
    fun `end the onboarding at a terminal step and refuse further submissions`(
        flowType: String,
        completedBefore: String,
        lastStepId: String,
        lastUserInput: String,
        terminalStepId: String,
        expectedStatus: String,
    ) {
        // Given
        dataSource.insertFlow("rejected-onboarding.json")
        val completedStepIds = completedBefore.trim().split(" ").filter { it != "-" }
        val jwt =
            if (completedStepIds.isEmpty()) {
                post("", """{"type": "${flowType.trim()}"}""", 200).extract().path("session.jwt")
            } else {
                onboardingWith(*completedStepIds.toTypedArray(), flowType = flowType.trim())
            }
        submit(jwt, lastStepId.trim(), lastUserInput.trim(), 200)

        // When
        val earlierStep = submit(jwt, "phone", """{"phone": "+37255599999"}""", 409)
        val terminalStep = submit(jwt, terminalStepId.trim(), "{}", 409)

        // Then
        assertThat(earlierStep.errorCode()).isEqualTo("STEP_NOT_ALLOWED")
        assertThat(terminalStep.errorCode()).isEqualTo("STEP_NOT_ALLOWED")
        assertThat(
            post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200).extract().path<String>("step.id"),
        ).isEqualTo(terminalStepId.trim())
        assertThat(
            dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = '${expectedStatus.trim()}'"),
        ).isEqualTo(1)
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions"))
            .isEqualTo(completedStepIds.size + 1)
    }

    @Test
    fun `reject next step with a jwt that is not valid`() {
        // When
        val response = post("/next-step", """{"session": {"jwt": "eyJ"}}""", 401)

        // Then
        assertThat(response.errorCode()).isEqualTo("INVALID_SESSION")
        assertThat(response.asMap()).doesNotContainKeys("step", "action")
    }

    @Test
    fun `reject next step when the onboarding no longer exists`() {
        // Given
        val jwt = onboardingWith("phone")
        dataSource.runSql("DELETE FROM onboardings")

        // When
        val response = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 404)

        // Then
        assertThat(response.errorCode()).isEqualTo("ONBOARDING_NOT_FOUND")
    }

    @Test
    fun `reject next step with an expired jwt`() {
        // Given
        val jwt = sessionJwtCodec.issue(OnboardingSession(UUID.randomUUID(), Instant.now().minusSeconds(60)))

        // When
        val response = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 401)

        // Then
        assertThat(response.errorCode()).isEqualTo("INVALID_SESSION")
    }

    @Test
    fun `reject a request missing required fields with the error envelope`() {
        // When
        val response = post("/steps", """{"stepId": "verify-phone", "session": {"jwt": "eyJ"}}""", 400)

        // Then
        assertThat(response.errorCode()).isEqualTo("INVALID_REQUEST")
        assertThat(response.asMap()).doesNotContainKeys("step", "action")
    }

    @Test
    fun `reject a malformed body with the error envelope`() {
        // When
        val response = post("", """{"type": """, 400)

        // Then
        assertThat(response.errorCode()).isEqualTo("INVALID_REQUEST")
    }

    private class ReceivedTerms(
        val startJwt: String,
        val jwt: String,
        val text: String,
        val version: String,
    ) {
        fun answer(
            accepted: Boolean,
            termsText: String = text,
        ) = """{"accepted": $accepted, "termsText": "$termsText", "termsVersion": "$version"}"""
    }

    private fun receiveTerms(
        flowType: String,
        hasWelcomeStep: Boolean,
    ): ReceivedTerms {
        val started = post("", """{"type": "$flowType"}""", 200)
        val startJwt = started.extract().path<String>("session.jwt")
        val received = if (hasWelcomeStep) submit(startJwt, "welcome", "{}", 200) else started

        return ReceivedTerms(
            startJwt,
            received.extract().path("session.jwt"),
            received.extract().path("step.payload.termsText"),
            received.extract().path("step.payload.termsVersion"),
        )
    }

    private fun onboardingWith(
        vararg completedStepIds: String,
        flowType: String = "PERSONAL",
    ): String {
        val onboardingId = UUID.randomUUID()
        dataSource.runSql(
            "INSERT INTO onboardings (id, flow_type, flow_version, expires_at) " +
                "VALUES ('$onboardingId', '$flowType', 1, now() + interval '1 hour')",
        )
        completedStepIds.forEachIndexed { index, stepId ->
            val version = completedStepIds.take(index).count { it == stepId } + 1
            dataSource.runSql(
                "INSERT INTO step_submissions (onboarding_id, step_id, submission_version, input, status) " +
                    "VALUES ('$onboardingId', '$stepId', $version, '{}', 'COMPLETED')",
            )
        }

        return sessionJwtCodec.issue(OnboardingSession(onboardingId, Instant.now().plusSeconds(3600)))
    }

    private fun completeSteps(vararg stepIds: String) {
        stepIds.forEachIndexed { index, stepId ->
            dataSource.runSql(
                "INSERT INTO step_submissions (onboarding_id, step_id, submission_version, input, status) " +
                    "SELECT id, '$stepId', ${index + 1}, '{}', 'COMPLETED' FROM onboardings",
            )
        }
    }

    private fun submit(
        jwt: String,
        stepId: String,
        userInput: String,
        expectedStatus: Int,
    ): ValidatableResponse =
        post("/steps", """{"stepId": "$stepId", "session": {"jwt": "$jwt"}, "userInput": $userInput}""", expectedStatus)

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

    private fun ValidatableResponse.asMap(): Map<String, Any> = extract().path("$")
}
