package onboarding.bff.api

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.options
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
import onboarding.bff.core.flow.countRows
import onboarding.bff.core.flow.runSql
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.File

@QuarkusTest
@QuarkusTestResource(RestAssuredTestResource::class)
@QuarkusTestResource(PostgresTestResource::class)
@TestHTTPEndpoint(OnboardingsResource::class)
class BankingDemoShould {
    @Inject
    private lateinit var dataSource: AgroalDataSource

    @CacheName("flows")
    private lateinit var flowCache: Cache

    @CacheName("newest-flows")
    private lateinit var newestFlowCache: Cache

    private lateinit var thirdParty: WireMockServer

    @BeforeEach
    fun startThirdPartyAndInsertDemoFlow() {
        thirdParty =
            WireMockServer(
                options().dynamicPort().usingFilesUnderDirectory("local-test/wiremock").globalTemplating(true),
            )
        thirdParty.start()
        val flow =
            File(
                "local-test/banking-flow.json",
            ).readText().replace("localhost:9091", "localhost:${thirdParty.port()}")
        dataSource.connection.use { connection ->
            connection.prepareStatement("INSERT INTO flow_definitions (document) VALUES (?::jsonb)").use {
                it.setString(1, flow)
                it.executeUpdate()
            }
        }
    }

    @AfterEach
    fun cleanUp() {
        thirdParty.stop()
        dataSource.runSql("DELETE FROM onboardings")
        dataSource.runSql("DELETE FROM flow_definitions")
        flowCache.invalidateAll().await().indefinitely()
        newestFlowCache.invalidateAll().await().indefinitely()
    }

    @Test
    fun `serve the packages from the third party when the onboarding starts`() {
        // When
        val started = post("", """{"type": "SIGNUP"}""", 200)

        // Then
        assertThat(started.extract().path<String>("step.id")).isEqualTo("browse-products")
        assertThat(started.extract().path<String>("action.type")).isEqualTo("SUBMIT_INPUT")
        assertThat(started.extract().path<List<String>>("step.payload.products.name"))
            .containsExactly("Basic", "Standard", "Premium")
    }

    @Test
    fun `save the version of the terms but not their text, and refuse terms that were changed`() {
        // Given
        val browsed = submit(start().jwt(), "browse-products", """{"package": "standard"}""")
        val text = browsed.extract().path<String>("step.payload.termsText")
        val version = browsed.extract().path<String>("step.payload.termsVersion")

        // When
        val changedText =
            submit(browsed.jwt(), "terms-acceptance", terms("$text!", version), expectedStatus = 403)
        val changedVersion =
            submit(browsed.jwt(), "terms-acceptance", terms(text, "2"), expectedStatus = 403)
        val accepted = submit(browsed.jwt(), "terms-acceptance", terms(text, version))

        // Then
        assertThat(changedText.errorCode()).isEqualTo("INPUT_TAMPERED")
        assertThat(changedVersion.errorCode()).isEqualTo("INPUT_TAMPERED")
        assertThat(accepted.extract().path<String>("step.id")).isEqualTo("phone-verification")
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'terms-acceptance' " +
                    "AND input = '{\"acceptTerms\": true, \"termsVersion\": \"$version\"}'::jsonb",
            ),
        ).isEqualTo(1)
    }

    @Test
    fun `refuse a wrong phone code and accept 4422`() {
        // Given
        val waiting = reachPhoneVerification()
        val challengeId = waiting.extract().path<String>("action.challengeId")
        val initiated = initiate(waiting.jwt(), challengeId, "OTP_SMS")

        // When
        val wrong = confirm(initiated.jwt(), challengeId, """{"code": "0000"}""", expectedStatus = 400)
        val right = confirm(initiated.jwt(), challengeId, """{"code": "4422"}""")

        // Then
        assertThat(wrong.errorCode()).isEqualTo("CHALLENGE_FAILED")
        assertThat(initiated.extract().path<String>("action.type")).isEqualTo("CONFIRM_CHALLENGE")
        assertThat(right.extract().path<String>("step.id")).isEqualTo("document-upload")
    }

    @Test
    fun `ask the app to start the identity SDK only once, then to capture the selfie`() {
        // Given
        val document = reachDocumentUpload()

        // When
        val identity = submit(document.jwt(), "document-upload", documentInput("passport"))
        val sdkSubmitted = submit(identity.jwt(), "identity-verification", """{"sdkSessionId": "sdk-1"}""")
        val challengeId = sdkSubmitted.extract().path<String>("action.challengeId")
        val initiated = initiate(sdkSubmitted.jwt(), challengeId, "KYC_IDENTITY")

        // Then
        assertThat(identity.extract().path<String>("action.type")).isEqualTo("SUBMIT_INPUT")
        assertThat(identity.extract().path<String>("step.payload.clientTask")).isEqualTo("INITIALIZE_IDENTITY_SDK")
        assertThat(sdkSubmitted.extract().path<String>("action.type")).isEqualTo("INITIATE_CHALLENGE")
        assertThat(sdkSubmitted.extract().path<Map<String, Any>>("step")).doesNotContainKey("payload")
        assertThat(initiated.extract().path<String>("action.type")).isEqualTo("CONFIRM_CHALLENGE")
        assertThat(initiated.extract().path<Map<String, Any>>("step")).doesNotContainKey("payload")
        assertThat(initiated.extract().path<String>("action.data.clientTask")).isEqualTo("CAPTURE_SELFIE")
        assertThat(initiated.extract().path<String>("action.data.sdkToken")).startsWith("token-")
    }

    @ParameterizedTest
    @CsvSource(
        "passport, onboarding-completed, COMPLETED, 88",
        "id_card, onboarding-rejected, REJECTED, 55",
    )
    fun `complete the onboarding for a passport and reject it for an ID card`(
        documentType: String,
        expectedStep: String,
        expectedStatus: String,
        expectedScore: Int,
    ) {
        // Given
        val document = reachDocumentUpload()
        val documentId = uploadToThirdParty(documentType)
        val identity = submit(document.jwt(), "document-upload", documentInput(documentType, documentId))
        val sdkSubmitted = submit(identity.jwt(), "identity-verification", """{"sdkSessionId": "sdk-1"}""")
        val challengeId = sdkSubmitted.extract().path<String>("action.challengeId")
        val initiated = initiate(sdkSubmitted.jwt(), challengeId, "KYC_IDENTITY")

        // When
        val ended = confirm(initiated.jwt(), challengeId, """{"verificationId": "verify-1"}""")

        // Then
        assertThat(ended.extract().path<String>("step.id")).isEqualTo(expectedStep)
        assertThat(ended.extract().path<String>("action.type")).isEqualTo("NONE")
        assertThat(
            dataSource.countRows("SELECT count(*) FROM onboardings WHERE status = '$expectedStatus'"),
        ).isEqualTo(1)
        assertThat(
            dataSource.countRows(
                "SELECT count(*) FROM step_submissions WHERE step_id = 'fraud-check' " +
                    "AND (result ->> 'score')::int = $expectedScore",
            ),
        ).isEqualTo(1)
        if (documentType == "passport") {
            val accessCode = ended.extract().path<String>("step.payload.accessCode")
            assertThat(ended.extract().path<String>("step.payload.call.url")).isEqualTo("/account.html")
            assertThat(
                dataSource.countRows(
                    "SELECT count(*) FROM step_submissions WHERE step_id = 'account-opening' " +
                        "AND result ->> 'accessCode' = '$accessCode'",
                ),
            ).isEqualTo(1)
        }
    }

    private fun reachPhoneVerification(): ValidatableResponse {
        val browsed = submit(start().jwt(), "browse-products", """{"package": "basic"}""")
        val text = browsed.extract().path<String>("step.payload.termsText")
        val version = browsed.extract().path<String>("step.payload.termsVersion")
        val accepted = submit(browsed.jwt(), "terms-acceptance", terms(text, version))

        return submit(accepted.jwt(), "phone-verification", """{"phone": "+31612345678"}""")
    }

    private fun reachDocumentUpload(): ValidatableResponse {
        val waiting = reachPhoneVerification()
        val challengeId = waiting.extract().path<String>("action.challengeId")
        val initiated = initiate(waiting.jwt(), challengeId, "OTP_SMS")

        return confirm(initiated.jwt(), challengeId, """{"code": "4422"}""")
    }

    private fun uploadToThirdParty(documentType: String): String =
        given()
            .contentType(ContentType.JSON)
            .body("""{"documentType": "$documentType", "fileName": "photo.jpg"}""")
            .`when`()
            .post("http://localhost:${thirdParty.port()}/documents/upload")
            .then()
            .statusCode(200)
            .extract()
            .path("documentId")

    private fun start(): ValidatableResponse = post("", """{"type": "SIGNUP"}""", 200)

    private fun terms(
        text: String,
        version: String,
    ) = """{"acceptTerms": true, "termsText": "$text", "termsVersion": "$version"}"""

    private fun documentInput(
        documentType: String,
        documentId: String = "doc-1",
    ) = """{"documentType": "$documentType", "documentId": "$documentId"}"""

    private fun submit(
        jwt: String,
        stepId: String,
        userInput: String,
        expectedStatus: Int = 200,
    ): ValidatableResponse =
        post("/steps", """{"session": {"jwt": "$jwt"}, "stepId": "$stepId", "userInput": $userInput}""", expectedStatus)

    private fun initiate(
        jwt: String,
        challengeId: String,
        challengeType: String,
    ): ValidatableResponse =
        post(
            "/challenges/initiate",
            """{"session": {"jwt": "$jwt"}, "challengeId": "$challengeId", "challengeType": "$challengeType"}""",
            200,
        )

    private fun confirm(
        jwt: String,
        challengeId: String,
        data: String,
        expectedStatus: Int = 200,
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

    private fun ValidatableResponse.errorCode(): String = extract().path("error.code")
}
