package onboarding.bff.api

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.containing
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
import onboarding.bff.core.flow.countRows
import onboarding.bff.core.flow.insertFlow
import onboarding.bff.core.flow.integrationAnswer
import onboarding.bff.core.flow.runSql
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

@QuarkusTest
@QuarkusTestResource(RestAssuredTestResource::class)
@QuarkusTestResource(PostgresTestResource::class)
@QuarkusTestResource(RecaptchaTestResource::class)
@QuarkusTestResource(IntegrationMockTestResource::class)
@TestHTTPEndpoint(OnboardingsResource::class)
class RestChallengeShould {
    @Inject
    private lateinit var dataSource: AgroalDataSource

    @CacheName("flows")
    private lateinit var flowCache: Cache

    @CacheName("newest-flows")
    private lateinit var newestFlowCache: Cache

    private lateinit var thirdParty: WireMockServer

    @BeforeEach
    fun seedFlows() {
        thirdParty.resetAll()
        dataSource.insertFlow("rest-challenge.json")
        dataSource.insertFlow("rest-challenge-later-step.json")
        dataSource.insertFlow("rest-challenge-url-value.json")
        dataSource.insertFlow("rest-challenge-structured-value.json")
        dataSource.insertFlow("rest-challenge-input-payload.json")
        thirdParty.stubFor(
            post(urlEqualTo("/otp/send")).willReturn(aResponse().withBody(integrationAnswer("otp-sent.json"))),
        )
    }

    @AfterEach
    fun cleanUp() {
        dataSource.runSql("DELETE FROM onboardings")
        dataSource.runSql("DELETE FROM flow_definitions")
        flowCache.invalidateAll().await().indefinitely()
        newestFlowCache.invalidateAll().await().indefinitely()
    }

    @ParameterizedTest
    @CsvSource("RESTCHALLENGE, false", "RESTCHALLENGE_LATER, true")
    fun `run a challenge through a third party, sending the phone, the challenge id and the code`(
        flowType: String,
        hasWelcomeStep: Boolean,
    ) {
        // Given
        thirdParty.stubFor(post(urlEqualTo("/otp/check")).willReturn(aResponse().withStatus(200)))
        val waiting = submitPhone(flowType, hasWelcomeStep)
        val challengeId = waiting.challengeId()

        // When
        val initiated = initiate(waiting.jwt(), challengeId, 200)
        val confirmed = confirm(initiated.jwt(), challengeId, "4422", 200)

        // Then
        assertThat(initiated.extract().path<Int>("action.data.expiresIn")).isEqualTo(300)
        assertThat(confirmed.extract().path<String>("step.id")).isEqualTo("done")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = 'COMPLETED'")).isEqualTo(1)
        thirdParty.verify(
            postRequestedFor(urlEqualTo("/otp/send"))
                .withRequestBody(containing("\"phone\":\"+31612345678\""))
                .withRequestBody(containing("\"challengeId\":\"$challengeId\"")),
        )
        thirdParty.verify(
            postRequestedFor(urlEqualTo("/otp/check"))
                .withRequestBody(containing("\"code\":\"4422\""))
                .withRequestBody(containing("\"challengeId\":\"$challengeId\"")),
        )
    }

    @ParameterizedTest
    @CsvSource("RESTCHALLENGE, false", "RESTCHALLENGE_LATER, true")
    fun `refuse a code the third party rejects, and complete nothing`(
        flowType: String,
        hasWelcomeStep: Boolean,
    ) {
        // Given
        thirdParty.stubFor(post(urlEqualTo("/otp/check")).willReturn(aResponse().withStatus(400)))
        val waiting = submitPhone(flowType, hasWelcomeStep)
        val initiated = initiate(waiting.jwt(), waiting.challengeId(), 200)

        // When
        val refused = confirm(initiated.jwt(), waiting.challengeId(), "0000", 400)

        // Then
        assertThat(refused.errorCode()).isEqualTo("CHALLENGE_FAILED")
        assertThat(dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = 'COMPLETED'")).isZero()
    }

    @ParameterizedTest
    @CsvSource("RESTCHALLENGE, false", "RESTCHALLENGE_LATER, true")
    fun `send the proof schema the flow configures with the confirm action`(
        flowType: String,
        hasWelcomeStep: Boolean,
    ) {
        // Given
        val waiting = submitPhone(flowType, hasWelcomeStep)

        // When
        val initiated = initiate(waiting.jwt(), waiting.challengeId(), 200)

        // Then
        assertThat(initiated.extract().path<String>("action.type")).isEqualTo("CONFIRM_CHALLENGE")
        assertThat(initiated.extract().path<String>("step.id")).isEqualTo("phone")
        assertThat(initiated.extract().path<List<String>>("action.schema.required")).containsExactly("code")
        assertThat(initiated.extract().path<Int>("action.data.expiresIn")).isEqualTo(300)
    }

    @ParameterizedTest
    @CsvSource("RESTCHALLENGE, false", "RESTCHALLENGE_LATER, true")
    fun `refuse a proof that does not match the configured schema, without asking the third party`(
        flowType: String,
        hasWelcomeStep: Boolean,
    ) {
        // Given
        thirdParty.stubFor(post(urlEqualTo("/otp/check")).willReturn(aResponse().withStatus(200)))
        val waiting = submitPhone(flowType, hasWelcomeStep)
        val initiated = initiate(waiting.jwt(), waiting.challengeId(), 200)

        // When
        val refused = confirmWith(initiated.jwt(), waiting.challengeId(), """{"pin": "4422"}""", 400)
        val confirmed = confirm(initiated.jwt(), waiting.challengeId(), "4422", 200)

        // Then
        assertThat(refused.errorCode()).isEqualTo("INVALID_INPUT")
        assertThat(confirmed.extract().path<String>("step.id")).isEqualTo("done")
        thirdParty.verify(1, postRequestedFor(urlEqualTo("/otp/check")))
    }

    @Test
    fun `send no proof schema and enforce none when the flow configures none`() {
        // Given
        thirdParty.stubFor(
            post(
                urlEqualTo("/otp/lookup?phone=%2B31612345678"),
            ).willReturn(aResponse().withBody(integrationAnswer("otp-sent.json"))),
        )
        thirdParty.stubFor(post(urlEqualTo("/otp/check")).willReturn(aResponse().withStatus(200)))
        val waiting = submitPhone("RESTCHALLENGE_URL", hasWelcomeStep = false)

        // When
        val initiated = initiate(waiting.jwt(), waiting.challengeId(), 200)
        val confirmed = confirmWith(initiated.jwt(), waiting.challengeId(), """{"code": 4422}""", 200)

        // Then
        assertThat(initiated.extract().path<Map<String, Any>>("action")).doesNotContainKey("schema")
        assertThat(confirmed.extract().path<String>("step.id")).isEqualTo("done")
    }

    @Test
    fun `send the input payload only while the app collects input, and keep the other payload fields`() {
        // Given
        val started = post("", """{"type": "RESTCHALLENGE_PAYLOAD"}""", 200)
        val submitted =
            post(
                "/steps",
                """{"stepId": "phone", "session": {"jwt": "${started.jwt()}"}, "userInput": {"phone": "+31612345678"}}""",
                200,
            )

        // When
        val initiated = initiate(submitted.jwt(), submitted.challengeId(), 200)
        val resumed = post("/next-step", """{"session": {"jwt": "${initiated.jwt()}"}}""", 200)

        // Then
        assertThat(started.extract().path<String>("action.type")).isEqualTo("SUBMIT_INPUT")
        assertThat(started.extract().path<Map<String, Any>>("step.payload"))
            .containsOnly(entry("brand", "ACME"), entry("clientTask", "INITIALIZE"))
        assertThat(submitted.extract().path<String>("action.type")).isEqualTo("INITIATE_CHALLENGE")
        assertThat(submitted.extract().path<Map<String, Any>>("step.payload")).containsOnly(entry("brand", "ACME"))
        assertThat(initiated.extract().path<String>("action.type")).isEqualTo("CONFIRM_CHALLENGE")
        assertThat(initiated.extract().path<Map<String, Any>>("step.payload")).containsOnly(entry("brand", "ACME"))
        assertThat(initiated.extract().path<String>("action.data.clientTask")).isEqualTo("CAPTURE")
        assertThat(resumed.extract().path<String>("action.type")).isEqualTo("INITIATE_CHALLENGE")
        assertThat(resumed.extract().path<Map<String, Any>>("step.payload")).containsOnly(entry("brand", "ACME"))
    }

    @Test
    fun `send a structured input value as its JSON text`() {
        // Given
        val started = post("", """{"type": "RESTCHALLENGE_STRUCT"}""", 200)
        val waiting =
            post(
                "/steps",
                """{"stepId": "phone", "session": {"jwt": "${started.jwt()}"},
                    "userInput": {"phone": "+31612345678", "details": {"city": "Tallinn"}}}""",
                200,
            )

        // When
        initiate(waiting.jwt(), waiting.challengeId(), 200)

        // Then
        thirdParty.verify(postRequestedFor(urlEqualTo("/otp/send")).withRequestBody(containing("Tallinn")))
    }

    @Test
    fun `encode the phone when it is part of the url`() {
        // Given
        thirdParty.stubFor(
            post(
                urlEqualTo("/otp/lookup?phone=%2B316%26x%3D1"),
            ).willReturn(aResponse().withBody(integrationAnswer("otp-sent.json"))),
        )
        val waiting = submitPhone("RESTCHALLENGE_URL", hasWelcomeStep = false, phone = "+316&x=1")

        // When
        val initiated = initiate(waiting.jwt(), waiting.challengeId(), 200)

        // Then
        assertThat(initiated.extract().path<Int>("action.data.expiresIn")).isEqualTo(300)
    }

    @Test
    fun `send another idempotency key for another code, and the same key when the code is sent again`() {
        // Given
        thirdParty.stubFor(post(urlEqualTo("/otp/check")).willReturn(aResponse().withStatus(400)))
        val waiting = submitPhone("RESTCHALLENGE", hasWelcomeStep = false)
        val initiated = initiate(waiting.jwt(), waiting.challengeId(), 200)

        // When
        confirm(initiated.jwt(), waiting.challengeId(), "0000", 400)
        confirm(initiated.jwt(), waiting.challengeId(), "0000", 400)
        confirm(initiated.jwt(), waiting.challengeId(), "1111", 400)

        // Then
        val keys =
            thirdParty.allServeEvents
                .filter {
                    it.request.url == "/otp/check"
                }.map { it.request.getHeader("Idempotency-Key") }
        assertThat(keys).hasSize(3)
        assertThat(keys.toSet()).hasSize(2)
    }

    @Test
    fun `answer 500 when the third party cannot send the code`() {
        // Given
        thirdParty.stubFor(post(urlEqualTo("/otp/send")).willReturn(aResponse().withStatus(500)))
        val waiting = submitPhone("RESTCHALLENGE", hasWelcomeStep = false)

        // When
        val failed = initiate(waiting.jwt(), waiting.challengeId(), 500)

        // Then
        assertThat(failed.errorCode()).isEqualTo("INTEGRATION_UNAVAILABLE")
    }

    private fun submitPhone(
        flowType: String,
        hasWelcomeStep: Boolean,
        phone: String = "+31612345678",
    ): ValidatableResponse {
        val started = post("", """{"type": "$flowType"}""", 200)
        val jwt =
            if (hasWelcomeStep) {
                post(
                    "/steps",
                    """{"stepId": "welcome", "session": {"jwt": "${started.jwt()}"}, "userInput": {}}""",
                    200,
                ).jwt()
            } else {
                started.jwt()
            }

        return post(
            "/steps",
            """{"stepId": "phone", "session": {"jwt": "$jwt"}, "userInput": {"phone": "$phone"}}""",
            200,
        )
    }

    private fun initiate(
        jwt: String,
        challengeId: String,
        expectedStatus: Int,
    ): ValidatableResponse =
        post(
            "/challenges/initiate",
            """{"session": {"jwt": "$jwt"}, "challengeId": "$challengeId", "challengeType": "OTP_SMS"}""",
            expectedStatus,
        )

    private fun confirm(
        jwt: String,
        challengeId: String,
        code: String,
        expectedStatus: Int,
    ): ValidatableResponse = confirmWith(jwt, challengeId, """{"code": "$code"}""", expectedStatus)

    private fun confirmWith(
        jwt: String,
        challengeId: String,
        data: String,
        expectedStatus: Int,
    ): ValidatableResponse =
        post(
            "/challenges/confirm",
            """{"session": {"jwt": "$jwt"}, "challengeId": "$challengeId", "data": $data}""",
            expectedStatus,
        )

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
