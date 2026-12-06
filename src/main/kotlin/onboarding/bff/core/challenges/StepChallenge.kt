package onboarding.bff.core.challenges

import com.fasterxml.jackson.databind.node.ObjectNode
import java.util.UUID

enum class ChallengeAction {
    INITIATE_CHALLENGE,
    CONFIRM_CHALLENGE,
}

data class StepChallenge(
    val challengeId: UUID,
    val next: ChallengeAction,
    val challengeTypes: List<String>? = null,
    val data: ObjectNode? = null,
    val schema: ObjectNode? = null,
)
