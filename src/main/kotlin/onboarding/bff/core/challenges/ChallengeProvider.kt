package onboarding.bff.core.challenges

import com.fasterxml.jackson.databind.node.ObjectNode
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

interface ChallengeProvider {
    val name: String

    val isConfigured: Boolean

    fun initiate(challengeId: UUID): ObjectNode

    fun confirm(
        challengeId: UUID,
        proof: ObjectNode,
    ): ChallengeResult
}
