package onboarding.bff.core.flow

import com.fasterxml.jackson.databind.node.ObjectNode
import onboarding.bff.core.exceptions.InvalidFlowException

data class Flow(
    val id: String,
    val type: String,
    val version: Int,
    val steps: List<StepDefinition>,
    val transitions: List<Transition>,
) {
    val entryStep: StepDefinition
        get() = steps.first { step -> transitions.none { it.to == step.id } }

    init {
        val problems = FlowValidator.validate(this)
        if (problems.isNotEmpty()) throw InvalidFlowException(problems)
    }
}

data class StepDefinition(
    val id: String,
    val type: String,
    val schema: ObjectNode? = null,
    val integration: ObjectNode? = null,
    val challenge: Challenge? = null,
    val payload: ObjectNode? = null,
    val maxAttempts: Int? = null,
    val timeoutSeconds: Int? = null,
)

data class Challenge(
    val options: List<ChallengeOption>,
    val passThroughOnTechnicalError: Boolean = false,
)

data class ChallengeOption(
    val type: String,
    val provider: String,
)

data class Transition(
    val from: String,
    val to: String,
    val `when`: String? = null,
)

const val COMPLETE_ONBOARDING = "COMPLETE_ONBOARDING"

const val REJECT_ONBOARDING = "REJECT_ONBOARDING"

val TERMINAL_STEP_TYPES = setOf(COMPLETE_ONBOARDING, REJECT_ONBOARDING)
