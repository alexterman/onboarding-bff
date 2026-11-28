package onboarding.bff.core.flow

import jakarta.enterprise.context.ApplicationScoped

@ApplicationScoped
class FlowResolver {
    fun resolveNextStep(
        flow: Flow,
        completedStepHistory: List<String>,
    ): StepDefinition {
        val nextStepId = nextStepId(flow, effectiveHistory(completedStepHistory))
        return flow.steps.first { it.id == nextStepId }
    }

    internal fun effectiveHistory(completedStepHistory: List<String>): List<String> {
        // The database keeps every completed submission and never marks one as cancelled.
        // Submitting a step again cancels the steps completed after it, so what still counts is replayed here.
        //
        // | Variable             | Contents                            | After going back to phone               |
        // |----------------------|-------------------------------------|-----------------------------------------|
        // | completedStepHistory | everything submitted, in order      | phone, captcha, initiate-otp, phone     |
        // | effectiveHistory     | only what still counts              | phone                                   |
        //
        // Without resubmissions the two are identical.
        val effectiveHistory = mutableListOf<String>()
        completedStepHistory.forEach { completedStep ->
            effectiveHistory.resetHistoryToTheCurrentStep(completedStep)
            if (completedStep !in effectiveHistory) effectiveHistory += completedStep
        }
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
