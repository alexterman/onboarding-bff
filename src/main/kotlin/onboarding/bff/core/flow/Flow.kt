package onboarding.bff.core.flow

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import dev.cel.runtime.CelRuntime
import io.github.oshai.kotlinlogging.KotlinLogging
import onboarding.bff.core.exceptions.InvalidFlowException
import onboarding.bff.core.exceptions.StepNotAllowedException
import onboarding.bff.core.onboarding.OnboardingStatus

private val logger = KotlinLogging.logger {}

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

    private val programs: Map<String, CelRuntime.Program> by lazy {
        transitions.mapNotNull { it.`if` }.distinct().associateWith { FlowConditions.compile(it) }
    }

    fun nextStep(completedSteps: List<CompletedStep>): StepDefinition {
        logger.debug {
            "nextStep [flowType: $type, version: $version, completedSteps: ${completedSteps.map { it.stepId }}]"
        }
        val nextStepId = nextStepId(effectiveHistory(completedSteps))

        logger.debug { "nextStep returns [stepId: $nextStepId]" }
        return steps.first { it.id == nextStepId }
    }

    fun step(id: String): StepDefinition = steps.first { it.id == id }

    fun submitFirst(stepId: String): StepDefinition {
        if (stepId != entryStep.id) throw StepNotAllowedException(stepId)

        return entryStep
    }

    fun submit(
        stepId: String,
        completedSteps: List<CompletedStep>,
    ): StepDefinition {
        val isNextOrCompleted =
            stepId == nextStep(completedSteps).id || stepId in effectiveHistory(completedSteps).map { it.stepId }
        if (!isNextOrCompleted) throw StepNotAllowedException(stepId)

        return step(stepId)
    }

    internal fun effectiveHistory(completedSteps: List<CompletedStep>): List<CompletedStep> {
        // The database keeps every completed submission and never marks one as cancelled.
        // Submitting a step again cancels the steps completed after it, so what still counts is replayed here.
        //
        // | Variable       | Contents                            | After going back to phone               |
        // |----------------|-------------------------------------|-----------------------------------------|
        // | completedSteps | everything submitted, in order      | phone, captcha, confirm-otp, phone      |
        // | effective      | only what still counts              | phone                                   |
        //
        // Without resubmissions the two are identical.
        logger.debug { "effectiveHistory [completedSteps: ${completedSteps.map { it.stepId }}]" }
        val effective = mutableListOf<CompletedStep>()
        completedSteps.forEach { completed ->
            val index = effective.indexOfFirst { it.stepId == completed.stepId }
            if (index >= 0) {
                effective.subList(index + 1, effective.size).clear()
                effective[index] = completed
            } else {
                effective += completed
            }
        }
        logger.debug { "effectiveHistory returns ${effective.map { it.stepId }}" }
        return effective
    }

    private fun nextStepId(effective: List<CompletedStep>): String {
        val lastCompleted = effective.lastOrNull() ?: return entryStep.id
        val transition =
            transitions.firstOrNull { it.from == lastCompleted.stepId }
                ?: error("Flow '$id' has no transition from '${lastCompleted.stepId}'")

        return transition.to ?: if (isTrue(checkNotNull(transition.`if`), effective)) {
            checkNotNull(transition.then)
        } else {
            checkNotNull(transition.`else`)
        }
    }

    private fun isTrue(
        condition: String,
        effective: List<CompletedStep>,
    ): Boolean = FlowConditions.evaluate(programs.getValue(condition), effective)
}

data class StepDefinition(
    val id: String,
    val type: String,
    val schema: ObjectNode? = null,
    val integration: Integration? = null,
    val challenge: Challenge? = null,
    val payload: ObjectNode? = null,
    val tamperingProtection: TamperingProtection? = null,
) {
    fun buildValueToStore(input: ObjectNode): ObjectNode? = tamperingProtection?.buildValueToStore(input)

    fun mergeValueToStore(
        input: ObjectNode,
        challengeDetails: ObjectNode,
    ): ObjectNode =
        buildValueToStore(input)?.let { challengeDetails.deepCopy().apply { setAll<JsonNode>(it) } } ?: challengeDetails

    val isTerminal: Boolean
        get() = type in TERMINAL_STEP_TYPES

    val onboardingStatus: OnboardingStatus
        get() =
            when (type) {
                COMPLETE_ONBOARDING -> OnboardingStatus.COMPLETED
                REJECT_ONBOARDING -> OnboardingStatus.REJECTED
                else -> OnboardingStatus.IN_PROGRESS
            }

    val challengeOption: ChallengeOption
        get() = checkNotNull(challenge).options.single()
}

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
    val storeResponse: Boolean = false,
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
) {
    val types: List<String>
        get() = options.map { it.type }
}

data class ChallengeOption(
    val type: String,
    val provider: String,
) {
    fun accepts(challengeType: String): Boolean = type == challengeType
}

data class Transition(
    val from: String,
    val to: String? = null,
    val `if`: String? = null,
    val then: String? = null,
    val `else`: String? = null,
) {
    val targets: List<String>
        get() = listOfNotNull(to, then, `else`)
}

const val INTERNAL = "INTERNAL"

const val COMPLETE_ONBOARDING = "COMPLETE_ONBOARDING"

const val REJECT_ONBOARDING = "REJECT_ONBOARDING"

private val TERMINAL_STEP_TYPES = setOf(COMPLETE_ONBOARDING, REJECT_ONBOARDING)
