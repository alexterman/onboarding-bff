package onboarding.bff.core.flow

import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.enterprise.context.ApplicationScoped

private val logger = KotlinLogging.logger {}

@ApplicationScoped
class FlowResolver {
    fun resolveNextStep(
        flow: Flow,
        effectiveHistory: List<String>,
    ): StepDefinition {
        logger.debug {
            "resolveNextStep [flowType: ${flow.type}, version: ${flow.version}, effectiveHistory: $effectiveHistory]"
        }
        val nextStepId = nextStepId(flow, effectiveHistory)

        logger.debug { "resolveNextStep returns [stepId: $nextStepId]" }
        return flow.steps.first { it.id == nextStepId }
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

    private fun nextStepId(
        flow: Flow,
        effectiveHistory: List<String>,
    ): String {
        val lastCompletedStep = effectiveHistory.lastOrNull() ?: return entryStepId(flow)
        return flow.transitions.firstOrNull { it.from == lastCompletedStep && it.`when` == null }?.to
            ?: error("Flow '${flow.id}' has no unconditional transition from '$lastCompletedStep'")
    }

    private fun entryStepId(flow: Flow): String =
        flow.steps
            .first { step ->
                flow.transitions.none {
                    it.to ==
                        step.id
                }
            }.id
}
