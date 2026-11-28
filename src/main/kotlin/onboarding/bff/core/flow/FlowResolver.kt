package onboarding.bff.core.flow

import jakarta.enterprise.context.ApplicationScoped

@ApplicationScoped
class FlowResolver {
    fun resolveNextStep(
        flow: Flow,
        completedStepHistory: List<String>,
    ): StepDefinition {
        val nextStepId = nextStepId(flow, validCompletedSteps(completedStepHistory))
        return flow.steps.first { it.id == nextStepId }
    }

    internal fun validCompletedSteps(completedStepHistory: List<String>): List<String> {
        val validSteps = mutableListOf<String>()
        completedStepHistory.forEach { completedStep ->
            validSteps.resetHistoryToTheCurrentStep(completedStep)
            if (completedStep !in validSteps) validSteps += completedStep
        }
        return validSteps
    }

    private fun MutableList<String>.resetHistoryToTheCurrentStep(currentStep: String) {
        val index = indexOf(currentStep)
        if (index >= 0) subList(index + 1, size).clear()
    }

    private fun nextStepId(
        flow: Flow,
        validCompletedSteps: List<String>,
    ): String {
        val lastCompletedStep = validCompletedSteps.lastOrNull() ?: return entryStepId(flow)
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
