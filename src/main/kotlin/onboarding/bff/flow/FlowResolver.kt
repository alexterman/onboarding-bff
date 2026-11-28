package onboarding.bff.flow

import jakarta.enterprise.context.ApplicationScoped

@ApplicationScoped
class FlowResolver {
    fun resolveNextStep(
        flow: FlowDefinition,
        completedStepHistory: List<String>,
    ): StepDefinition {
        val nextStepId = nextStepIdAfter(flow, validCompletedSteps(completedStepHistory))
        return flow.steps.first { it.id == nextStepId }
    }

    internal fun validCompletedSteps(completedStepHistory: List<String>): List<String> {
        val validSteps = mutableListOf<String>()
        completedStepHistory.forEach { completedStep ->
            invalidateStepsCompletedAfter(completedStep, validSteps)
            if (completedStep !in validSteps) validSteps += completedStep
        }
        return validSteps
    }

    private fun invalidateStepsCompletedAfter(
        resubmittedStep: String,
        validSteps: MutableList<String>,
    ) {
        val index = validSteps.indexOf(resubmittedStep)
        if (index >= 0) validSteps.subList(index + 1, validSteps.size).clear()
    }

    private fun nextStepIdAfter(
        flow: FlowDefinition,
        validCompletedSteps: List<String>,
    ): String {
        val lastCompletedStep = validCompletedSteps.lastOrNull() ?: return entryStepId(flow)
        return stepIdFollowing(flow, lastCompletedStep)
    }

    private fun entryStepId(flow: FlowDefinition): String =
        flow.steps
            .first { step ->
                flow.transitions.none {
                    it.to ==
                        step.id
                }
            }.id

    private fun stepIdFollowing(
        flow: FlowDefinition,
        completedStepId: String,
    ): String =
        flow.transitions.firstOrNull { it.from == completedStepId && it.`when` == null }?.to
            ?: error("Flow '${flow.id}' has no unconditional transition from '$completedStepId'")
}
