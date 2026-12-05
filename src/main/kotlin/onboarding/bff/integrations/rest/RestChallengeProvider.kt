package onboarding.bff.integrations.rest

import com.fasterxml.jackson.databind.node.ObjectNode
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.challenges.ChallengeCall
import onboarding.bff.core.challenges.ChallengeProvider
import onboarding.bff.core.challenges.ChallengeResult
import onboarding.bff.core.challenges.ChallengeStatus
import onboarding.bff.core.exceptions.ChallengeFailedException
import onboarding.bff.core.exceptions.PermanentIntegrationFailureException
import onboarding.bff.core.integrations.IntegrationExecutor
import onboarding.bff.core.integrations.REST_PROVIDER
import onboarding.bff.core.integrations.ResponseMapper
import onboarding.bff.core.integrations.toPlaceholderText
import java.security.MessageDigest

private val logger = KotlinLogging.logger {}

@ApplicationScoped
class RestChallengeProvider(
    private val executor: IntegrationExecutor,
) : ChallengeProvider {
    override val name = REST_PROVIDER

    override val isConfigured = true

    override fun initiate(call: ChallengeCall): ObjectNode {
        logger.debug { "initiate [challengeId: ${call.challengeId}]" }
        val matched =
            executor.callMatching(checkNotNull(call.option.initiate), call.context, "${call.challengeId}:initiate") {
                findValue(call, null, it)
            }
        val data = ResponseMapper.pick(matched.answer, matched.rule)
        logger.debug { "initiate returns $data" }

        return data
    }

    override fun confirm(
        call: ChallengeCall,
        proof: ObjectNode,
    ): ChallengeResult {
        logger.debug {
            "confirm [challengeId: ${call.challengeId}, proofFields: ${proof.fieldNames().asSequence().toList()}]"
        }
        val matched =
            executor.callMatching(checkNotNull(call.option.confirm), call.context, buildConfirmKey(call, proof)) {
                findValue(call, proof, it)
            }
        val result =
            ChallengeResult(
                ChallengeStatus.valueOf(checkNotNull(matched.rule.outcome)),
                ResponseMapper.pick(matched.answer, matched.rule),
            )
        logger.debug { "confirm returns $result" }

        return result
    }

    private fun buildConfirmKey(
        call: ChallengeCall,
        proof: ObjectNode,
    ): String {
        val proofHash = MessageDigest.getInstance("SHA-256").digest(proof.toString().toByteArray()).take(8)

        return "${call.challengeId}:confirm:" + proofHash.joinToString("") { "%02x".format(it) }
    }

    private fun findValue(
        call: ChallengeCall,
        proof: ObjectNode?,
        name: String,
    ): String? =
        when {
            name == "challengeId" -> {
                call.challengeId.toString()
            }

            name.startsWith("input.") -> {
                call.input.get(name.removePrefix("input."))?.toPlaceholderText()
                    ?: throw PermanentIntegrationFailureException("the saved input has no field for '$name'")
            }

            name.startsWith("proof.") && proof != null -> {
                proof.get(name.removePrefix("proof."))?.toPlaceholderText()
                    ?: throw ChallengeFailedException("the proof has no field for '$name'")
            }

            else -> {
                null
            }
        }
}
