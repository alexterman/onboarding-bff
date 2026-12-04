package onboarding.bff.core.flow

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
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

    fun nextStep(completedStepHistory: List<String>): StepDefinition {
        logger.debug { "nextStep [flowType: $type, version: $version, completedStepHistory: $completedStepHistory]" }
        val nextStepId = nextStepId(effectiveHistory(completedStepHistory))

        logger.debug { "nextStep returns [stepId: $nextStepId]" }
        return steps.first { it.id == nextStepId }
    }

    fun step(id: String): StepDefinition = steps.first { it.id == id }

    fun submitFirst(stepId: String): StepDefinition {
        if (stepId != entryStep.id) throw StepNotAllowedException(stepId)

        return nextStep(listOf(stepId))
    }

    fun submit(
        stepId: String,
        completedStepHistory: List<String>,
    ): StepDefinition {
        val isNextOrCompleted =
            stepId == nextStep(completedStepHistory).id || stepId in effectiveHistory(completedStepHistory)
        if (!isNextOrCompleted) throw StepNotAllowedException(stepId)

        return nextStep(completedStepHistory + stepId)
    }

    internal fun effectiveHistory(completedStepHistory: List<String>): List<String> {
        // The database keeps every completed submission and never marks one as cancelled.
        // Submitting a step again cancels the steps completed after it, so what still counts is replayed here.
        //
        // | Variable             | Contents                            | After going back to phone               |
        // |----------------------|-------------------------------------|-----------------------------------------|
        // | completedStepHistory | everything submitted, in order      | phone, captcha, confirm-otp, phone      |
        // | effectiveHistory     | only what still counts              | phone                                   |
        //
        // Without resubmissions the two are identical.
        logger.debug { "effectiveHistory [completedStepHistory: $completedStepHistory]" }
        val effectiveHistory = mutableListOf<String>()
        completedStepHistory.forEach { completedStep ->
            effectiveHistory.resetHistoryToTheCurrentStep(completedStep)
            if (completedStep !in effectiveHistory) effectiveHistory += completedStep
        }
        logger.debug { "effectiveHistory returns $effectiveHistory" }
        return effectiveHistory
    }

    private fun MutableList<String>.resetHistoryToTheCurrentStep(currentStep: String) {
        val index = indexOf(currentStep)
        if (index >= 0) subList(index + 1, size).clear()
    }

    private fun nextStepId(effectiveHistory: List<String>): String {
        val lastCompletedStep = effectiveHistory.lastOrNull() ?: return entryStep.id
        return transitions.firstOrNull { it.from == lastCompletedStep && it.`when` == null }?.to
            ?: error("Flow '$id' has no unconditional transition from '$lastCompletedStep'")
    }
}

data class StepDefinition(
    val id: String,
    val type: String,
    val schema: ObjectNode? = null,
    val integration: Integration? = null,
    val challenge: Challenge? = null,
    val payload: ObjectNode? = null,
) {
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
    val to: String,
    val `when`: String? = null,
)

const val COMPLETE_ONBOARDING = "COMPLETE_ONBOARDING"

const val REJECT_ONBOARDING = "REJECT_ONBOARDING"

private val TERMINAL_STEP_TYPES = setOf(COMPLETE_ONBOARDING, REJECT_ONBOARDING)
