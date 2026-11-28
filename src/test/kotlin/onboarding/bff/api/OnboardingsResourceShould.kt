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
import onboarding.bff.configs.PostgresTestResource
import onboarding.bff.configs.RestAssuredTestResource
import onboarding.bff.core.flow.FlowRegistry
import onboarding.bff.core.flow.countRows
import onboarding.bff.core.flow.insertFlow
import onboarding.bff.core.flow.runSql
import onboarding.bff.security.SessionJwtCodec
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Instant
import java.util.UUID

@QuarkusTest
@QuarkusTestResource(RestAssuredTestResource::class)
@QuarkusTestResource(PostgresTestResource::class)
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

    @BeforeEach
    fun seedFlow() {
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
        assertThat(started.extract().path<String>("nextStep.id")).isEqualTo("phone")
        assertThat(started.extract().path<String>("nextStep.type")).isEqualTo("USER_INPUT")
        assertThat(started.extract().path<List<String>>("nextStep.schema.required")).containsExactly("phone")
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM onboardings WHERE flow_type = 'PERSONAL' AND status = 'IN_PROGRESS'",
            ),
        ).isEqualTo(1)

        val phoneSubmitted = submit(jwt, "phone", """{"phone": "+37255512345"}""", 200)
        assertThat(phoneSubmitted.extract().path<String>("nextStep.id")).isEqualTo("captcha")

        completeSteps("captcha", "initiate-otp")

        val resumed = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200)
        assertThat(resumed.extract().path<String>("nextStep.id")).isEqualTo("confirm-otp")

        val completed = submit(jwt, "confirm-otp", """{"code": "1234"}""", 200)
        assertThat(completed.extract().path<String>("nextStep.type")).isEqualTo("COMPLETE_ONBOARDING")
        assertThat(completed.extract().path<String>("nextStep.payload.call.url")).isEqualTo("/api/v1/home")
        assertThat(completed.extract().path<String>("nextStep.payload.jwt")).isEqualTo("example-app-token")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = 'COMPLETED'"))
            .isEqualTo(1)
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'phone' AND submission_version = 1 AND status = 'COMPLETED' AND input ->> 'phone' = '+37255512345'",
            ),
        ).isEqualTo(1)
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'confirm-otp' AND status = 'COMPLETED' AND input ->> 'code' = '1234'",
            ),
        ).isEqualTo(1)
    }

    @ParameterizedTest
    @CsvSource(
        "phone | - | {}",
        "phone | - | {\"phone\": 123}",
        "confirm-otp | phone captcha initiate-otp | {}",
        "confirm-otp | phone captcha initiate-otp | {\"code\": \"12\"}",
        "confirm-otp | phone captcha initiate-otp | {\"code\": \"12345\"}",
        delimiter = '|',
    )
    fun `reject submitting input that does not match the step schema`(
        stepId: String,
        completedBefore: String,
        userInput: String,
    ) {
        val jwt = post("", """{"type": "PERSONAL"}""", 200).extract().path<String>("session.jwt")
        val completedStepIds = completedBefore.trim().split(" ").filter { it != "-" }
        completeSteps(*completedStepIds.toTypedArray())

        val response = submit(jwt, stepId.trim(), userInput.trim(), 400)

        assertThat(response.errorCode()).isEqualTo("INVALID_INPUT")
        assertThat(response.asMap()).doesNotContainKey("nextStep")
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions")).isEqualTo(completedStepIds.size)
    }

    @Test
    fun `accept resubmitting an earlier completed step and send the customer back to the step after it`() {
        // Given
        val jwt = post("", """{"type": "PERSONAL"}""", 200).extract().path<String>("session.jwt")
        submit(jwt, "phone", """{"phone": "+37255512345"}""", 200)
        completeSteps("captcha")

        // When
        val resubmitted = submit(jwt, "phone", """{"phone": "+37255599999"}""", 200)

        // Then
        assertThat(resubmitted.extract().path<String>("nextStep.id")).isEqualTo("captcha")
        assertThat(
            post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200).extract().path<String>("nextStep.id"),
        ).isEqualTo("captcha")
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'phone' AND submission_version = 1 AND input ->> 'phone' = '+37255512345'",
            ),
        ).isEqualTo(1)
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'phone' AND submission_version = 2 AND input ->> 'phone' = '+37255599999'",
            ),
        ).isEqualTo(1)
    }

    @Test
    fun `reject submitting a step cancelled by resubmitting an earlier one`() {
        // Given
        val jwt = post("", """{"type": "PERSONAL"}""", 200).extract().path<String>("session.jwt")
        completeSteps("phone", "captcha", "initiate-otp")
        submit(jwt, "phone", """{"phone": "+37255599999"}""", 200)

        // When
        val response = submit(jwt, "initiate-otp", "{}", 409)

        // Then
        assertThat(response.errorCode()).isEqualTo("STEP_NOT_ALLOWED")
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions")).isEqualTo(4)
    }

    @Test
    fun `reject submitting a step that is not the next step`() {
        val jwt = post("", """{"type": "PERSONAL"}""", 200).extract().path<String>("session.jwt")

        val response = submit(jwt, "confirm-otp", """{"code": "1234"}""", 409)

        assertThat(response.errorCode()).isEqualTo("STEP_NOT_ALLOWED")
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions")).isZero()
    }

    @Test
    fun `answer not implemented when submitting a challenge step`() {
        val jwt = post("", """{"type": "PERSONAL"}""", 200).extract().path<String>("session.jwt")
        completeSteps("phone")

        val response = submit(jwt, "captcha", """{"token": "any"}""", 501)

        assertThat(response.errorCode()).isEqualTo("NOT_IMPLEMENTED")
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions")).isEqualTo(1)
    }

    @Test
    fun `keep an onboarding on its flow version after a newer one is added`() {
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
        assertThat(resumed.extract().path<String>("nextStep.id")).isEqualTo("phone")
        assertThat(submitted.extract().path<String>("nextStep.id")).isEqualTo("captcha")
        assertThat(startedAfterwards.extract().path<String>("nextStep.id")).isEqualTo("email")
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM onboardings WHERE flow_type = 'PERSONAL' AND flow_version = 1",
            ),
        ).isEqualTo(1)
    }

    @Test
    fun `reject starting an onboarding of an unknown flow type`() {
        val response = post("", """{"type": "UNKNOWN"}""", 400)

        assertThat(response.errorCode()).isEqualTo("UNKNOWN_FLOW_TYPE")
        assertThat(response.asMap()).doesNotContainKey("nextStep")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings")).isZero()
    }

    @ParameterizedTest
    @CsvSource(
        "phone captcha | initiate-otp",
        "phone captcha initiate-otp captcha | initiate-otp",
        "phone captcha initiate-otp captcha captcha initiate-otp captcha phone | captcha",
        delimiter = '|',
    )
    fun `answer next step following the last valid completed step`(
        completedStepHistory: String,
        expectedNextStepId: String,
    ) {
        val jwt = post("", """{"type": "PERSONAL"}""", 200).extract().path<String>("session.jwt")
        completeSteps(*completedStepHistory.trim().split(" ").toTypedArray())

        val response = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200)

        assertThat(response.extract().path<String>("nextStep.id")).isEqualTo(expectedNextStepId.trim())
    }

    @Test
    fun `answer next step with the rejection step and its payload`() {
        dataSource.insertFlow("rejected-onboarding.json")
        val jwt = post("", """{"type": "REJECTED"}""", 200).extract().path<String>("session.jwt")
        completeSteps("phone")

        val response = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200)

        assertThat(response.extract().path<String>("nextStep.type")).isEqualTo("REJECT_ONBOARDING")
        assertThat(
            response.extract().path<String>("nextStep.payload.message"),
        ).isEqualTo("We could not open an account for you.")
    }

    @ParameterizedTest
    @CsvSource(
        "PERSONAL | phone captcha initiate-otp | confirm-otp | {\"code\": \"1234\"} | onboarding-completed | COMPLETED",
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
        val jwt = post("", """{"type": "${flowType.trim()}"}""", 200).extract().path<String>("session.jwt")
        val completedStepIds = completedBefore.trim().split(" ").filter { it != "-" }
        completeSteps(*completedStepIds.toTypedArray())
        submit(jwt, lastStepId.trim(), lastUserInput.trim(), 200)

        // When
        val earlierStep = submit(jwt, "phone", """{"phone": "+37255599999"}""", 409)
        val terminalStep = submit(jwt, terminalStepId.trim(), "{}", 409)

        // Then
        assertThat(earlierStep.errorCode()).isEqualTo("STEP_NOT_ALLOWED")
        assertThat(terminalStep.errorCode()).isEqualTo("STEP_NOT_ALLOWED")
        assertThat(
            post("/next-step", """{"session": {"jwt": "$jwt"}}""", 200).extract().path<String>("nextStep.id"),
        ).isEqualTo(terminalStepId.trim())
        assertThat(
            dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = '${expectedStatus.trim()}'"),
        ).isEqualTo(1)
        assertThat(dataSource.countRows("SELECT count(*) FROM step_submissions"))
            .isEqualTo(completedStepIds.size + 1)
    }

    @Test
    fun `reject next step with a jwt that is not valid`() {
        val response = post("/next-step", """{"session": {"jwt": "eyJ"}}""", 401)

        assertThat(response.errorCode()).isEqualTo("INVALID_SESSION")
        assertThat(response.asMap()).doesNotContainKey("nextStep")
    }

    @Test
    fun `reject next step when the onboarding no longer exists`() {
        val jwt = post("", """{"type": "PERSONAL"}""", 200).extract().path<String>("session.jwt")
        dataSource.runSql("DELETE FROM onboardings")

        post("/next-step", """{"session": {"jwt": "$jwt"}}""", 404).errorCode().let {
            assertThat(it).isEqualTo("ONBOARDING_NOT_FOUND")
        }
    }

    @Test
    fun `reject next step with an expired jwt`() {
        val jwt = sessionJwtCodec.issue(UUID.randomUUID(), Instant.now().minusSeconds(60))

        val response = post("/next-step", """{"session": {"jwt": "$jwt"}}""", 401)

        assertThat(response.errorCode()).isEqualTo("INVALID_SESSION")
    }

    @Test
    fun `reject a request missing required fields with the error envelope`() {
        val response = post("/steps", """{"stepId": "verify-phone", "session": {"jwt": "eyJ"}}""", 400)

        assertThat(response.errorCode()).isEqualTo("INVALID_REQUEST")
        assertThat(response.asMap()).doesNotContainKey("nextStep")
    }

    @Test
    fun `reject a malformed body with the error envelope`() {
        val response = post("", """{"type": """, 400)

        assertThat(response.errorCode()).isEqualTo("INVALID_REQUEST")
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
