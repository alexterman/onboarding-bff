package onboarding.bff.core.challenges

import com.fasterxml.jackson.databind.node.ObjectNode
import onboarding.bff.core.flow.ChallengeOption
import onboarding.bff.core.integrations.IntegrationContext
import java.util.UUID

enum class ChallengeStatus {
    PASSED,
    FAILED,
    ERROR,
}

data class ChallengeResult(
    val status: ChallengeStatus,
    val details: ObjectNode,
)

data class ChallengeCall(
    val challengeId: UUID,
    val option: ChallengeOption,
    val input: ObjectNode,
    val context: IntegrationContext,
)

interface ChallengeProvider {
    val name: String

    val isConfigured: Boolean

    fun initiate(call: ChallengeCall): ObjectNode

    fun confirm(
        call: ChallengeCall,
        proof: ObjectNode,
    ): ChallengeResult
}
