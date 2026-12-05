package onboarding.bff.integrations.recaptcha

import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import com.google.api.gax.rpc.ApiException
import com.google.api.gax.rpc.StatusCode
import com.google.cloud.recaptchaenterprise.v1.RecaptchaEnterpriseServiceClient
import com.google.cloud.recaptchaenterprise.v1.RecaptchaEnterpriseServiceSettings
import com.google.recaptchaenterprise.v1.Assessment
import com.google.recaptchaenterprise.v1.Event
import com.google.recaptchaenterprise.v1.ProjectName
import io.github.oshai.kotlinlogging.KotlinLogging
import io.quarkus.runtime.Startup
import jakarta.annotation.PreDestroy
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.challenges.ChallengeCall
import onboarding.bff.core.challenges.ChallengeProvider
import onboarding.bff.core.challenges.ChallengeResult
import onboarding.bff.core.challenges.ChallengeStatus
import java.util.UUID

private val logger = KotlinLogging.logger {}

@Startup
@ApplicationScoped
class RecaptchaGoogleProvider(
    private val config: RecaptchaConfig,
    private val connection: RecaptchaConnection,
) : ChallengeProvider {
    private val settings = RecaptchaSettings.from(config)
    private val client = settings?.let { createClient(it) }

    override val name = "RECAPTCHA_GOOGLE"

    override val isConfigured = settings != null

    override fun initiate(call: ChallengeCall): ObjectNode {
        logger.debug { "initiate [challengeId: ${call.challengeId}]" }
        val data =
            JsonNodeFactory.instance
                .objectNode()
                .put("widget", name)
                .put("siteKey", configuredSettings().siteKey)
                .put("action", config.action())
        logger.debug { "initiate returns $data" }

        return data
    }

    override fun confirm(
        call: ChallengeCall,
        proof: ObjectNode,
    ): ChallengeResult {
        val challengeId = call.challengeId
        logger.debug { "confirm [challengeId: $challengeId, proofFields: ${proof.fieldNames().asSequence().toList()}]" }
        val token = proof.path("token").asText()
        val result =
            if (token.isEmpty()) failed(details().put("invalidReason", "MISSING")) else assess(challengeId, token)
        logger.debug { "confirm returns $result" }

        return result
    }

    @PreDestroy
    fun close() {
        client?.close()
    }

    private fun createClient(settings: RecaptchaSettings): RecaptchaEnterpriseServiceClient {
        val clientSettings = RecaptchaEnterpriseServiceSettings.newBuilder()
        clientSettings.setCredentialsProvider(connection.credentialsProvider(settings))
        clientSettings.setTransportChannelProvider(connection.transportChannelProvider())
        clientSettings
            .createAssessmentSettings()
            .setRetryableCodes(emptySet())
            .setSimpleTimeoutNoRetriesDuration(config.timeout())

        return RecaptchaEnterpriseServiceClient.create(clientSettings.build())
    }

    private fun assess(
        challengeId: UUID,
        token: String,
    ): ChallengeResult =
        try {
            toResult(createAssessment(token))
        } catch (e: ApiException) {
            toResult(challengeId, e)
        }

    private fun createAssessment(token: String): Assessment {
        val settings = configuredSettings()
        val event =
            Event
                .newBuilder()
                .setToken(token)
                .setSiteKey(settings.siteKey)
                .setExpectedAction(config.action())
        val assessment = Assessment.newBuilder().setEvent(event).build()

        return checkNotNull(client).createAssessment(ProjectName.of(settings.projectId), assessment)
    }

    private fun toResult(assessment: Assessment): ChallengeResult {
        val token = assessment.tokenProperties
        val score = assessment.riskAnalysis.score
        val details = details().put("score", score).put("action", token.action)
        val reasons = details.putArray("reasons")
        assessment.riskAnalysis.reasonsList.forEach { reasons.add(it.name) }
        if (!token.valid) details.put("invalidReason", token.invalidReason.name)

        val passed =
            token.valid &&
                token.action.equals(config.action(), ignoreCase = true) &&
                score >= config.minimumScore()
        return if (passed) ChallengeResult(ChallengeStatus.PASSED, details) else failed(details)
    }

    private fun toResult(
        challengeId: UUID,
        exception: ApiException,
    ): ChallengeResult {
        val code = exception.statusCode.code
        val details = details().put("error", code.name)
        if (code == StatusCode.Code.INVALID_ARGUMENT) return failed(details)

        logger.error(exception) { "reCAPTCHA assessment failed [challengeId: $challengeId, code: $code]" }
        return ChallengeResult(ChallengeStatus.ERROR, details)
    }

    private fun failed(details: ObjectNode) = ChallengeResult(ChallengeStatus.FAILED, details)

    private fun details(): ObjectNode = JsonNodeFactory.instance.objectNode()

    private fun configuredSettings(): RecaptchaSettings = checkNotNull(settings) { "reCAPTCHA is not configured" }
}
