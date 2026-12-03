package onboarding.bff.core.flow

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.node.JsonNodeFactory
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
    val integration: Integration? = null,
    val challenge: Challenge? = null,
    val payload: ObjectNode? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class Integration(
    val type: String,
    val connectivity: Connectivity,
    val dataContract: DataContract,
)

data class Connectivity(
    val url: String,
    val method: String,
    val retries: Int,
    val timeoutSeconds: Int,
)

data class DataContract(
    val response: List<ResponseRule>,
    val request: RequestContract = RequestContract(),
)

data class ResponseRule(
    val status: List<String>,
    val map: ObjectNode,
)

data class RequestContract(
    val headers: Map<String, String> = emptyMap(),
    val payload: ObjectNode = JsonNodeFactory.instance.objectNode(),
)

data class Challenge(
    val options: List<ChallengeOption>,
    val passThroughOnTechnicalError: Boolean,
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
