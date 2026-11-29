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
    val challengeType: String? = null,
    val provider: String? = null,
    val config: ObjectNode? = null,
    val payload: ObjectNode? = null,
    val maxAttempts: Int? = null,
    val timeoutSeconds: Int? = null,
    val passThroughOnTechnicalError: Boolean = false,
)

data class Transition(
    val from: String,
    val to: String,
    val `when`: String? = null,
)

const val CHALLENGE = "CHALLENGE"

const val COMPLETE_ONBOARDING = "COMPLETE_ONBOARDING"

const val REJECT_ONBOARDING = "REJECT_ONBOARDING"

val TERMINAL_STEP_TYPES = setOf(COMPLETE_ONBOARDING, REJECT_ONBOARDING)
