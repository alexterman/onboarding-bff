package onboarding.bff.core.challenges

import com.fasterxml.jackson.databind.node.ObjectNode
import onboarding.bff.core.flow.StepDefinition

enum class ChallengeStatus {
    PASSED,
    FAILED,
    ERROR,
}

data class ChallengeResult(
    val status: ChallengeStatus,
    val details: ObjectNode,
)

interface ChallengeProvider {
    val name: String

    val isConfigured: Boolean

    fun publicSettings(): ObjectNode

    fun verify(
        step: StepDefinition,
        userInput: ObjectNode,
    ): ChallengeResult
}
