package onboarding.bff.core.flow

internal object FlowValidator {
    fun validate(flow: Flow): List<String> =
        validateConnections(flow)
            .ifEmpty { validateSingleEntryStep(flow) }
            .ifEmpty { validateStartStepIsFirst(flow) }
            .ifEmpty { validateNoCycles(flow) + validateAllStepsAreReachable(flow) }

    private fun validateConnections(flow: Flow): List<String> =
        buildList {
            addAll(this@FlowValidator.validateStepIdsAreUnique(flow))
            addAll(this@FlowValidator.validateSingleStartStep(flow))
            addAll(this@FlowValidator.validateStartStepHasNoInputOrChallenge(flow))
            addAll(this@FlowValidator.validateChallengeTypesAreUniquePerStep(flow))
            addAll(this@FlowValidator.validateTransitionsConnectExistingSteps(flow))
            addAll(this@FlowValidator.validateTerminalStepsHaveNoOutgoingTransition(flow))
            addAll(this@FlowValidator.validateOtherStepsHaveOutgoingTransition(flow))
        }

    private fun validateStepIdsAreUnique(flow: Flow): List<String> =
        flow.steps
            .groupBy { it.id }
            .filterValues { it.size > 1 }
            .keys
            .map { "duplicate step id '$it'" }

    private fun validateSingleStartStep(flow: Flow): List<String> {
        val startStepCount = flow.steps.count { it.type == START }
        if (startStepCount == 1) return emptyList()

        return listOf("a flow needs exactly one START step, found $startStepCount")
    }

    private fun validateStartStepHasNoInputOrChallenge(flow: Flow): List<String> =
        flow.steps
            .filter { it.type == START && (it.schema != null || it.challenge != null) }
            .map { "START step '${it.id}' cannot have input or a challenge yet" }

    private fun validateChallengeTypesAreUniquePerStep(flow: Flow): List<String> =
        flow.steps.flatMap { step ->
            step.challenge
                ?.options
                .orEmpty()
                .groupBy { it.type }
                .filterValues { it.size > 1 }
                .keys
                .map { "step '${step.id}' has more than one challenge option of type '$it'" }
        }

    private fun validateStartStepIsFirst(flow: Flow): List<String> {
        if (flow.startStep.id in entryStepIds(flow)) return emptyList()

        return listOf("START step '${flow.startStep.id}' must be the first step")
    }

    private fun validateTransitionsConnectExistingSteps(flow: Flow): List<String> {
        val stepIds = flow.steps.map { it.id }.toSet()
        return flow.transitions.flatMap {
            listOfNotNull(
                "transition from '${it.from}' is not a step".takeIf { _ -> it.from !in stepIds },
                "transition to '${it.to}' is not a step".takeIf { _ -> it.to !in stepIds },
            )
        }
    }

    private fun validateTerminalStepsHaveNoOutgoingTransition(flow: Flow): List<String> {
        val terminalStepIds = terminalStepIds(flow)
        return flow.transitions
            .filter { it.from in terminalStepIds }
            .map { "terminal step '${it.from}' must not have outgoing transitions" }
    }

    private fun validateOtherStepsHaveOutgoingTransition(flow: Flow): List<String> {
        val stepIdsWithOutgoingTransition = flow.transitions.map { it.from }.toSet()
        return buildList {
            addAll(flow.steps.map { it.id })
            removeAll(stepIdsWithOutgoingTransition)
            removeAll(terminalStepIds(flow))
        }.sorted()
            .map { "step '$it' has no outgoing transition and is not a terminal step" }
    }

    private fun validateSingleEntryStep(flow: Flow): List<String> {
        val entryStepIds = entryStepIds(flow)
        return when {
            entryStepIds.isEmpty() -> listOf("no entry step: every step has an incoming transition")
            entryStepIds.size > 1 -> listOf("more than one entry step: ${entryStepIds.sorted().joinToString()}")
            else -> emptyList()
        }
    }

    private fun validateNoCycles(flow: Flow): List<String> {
        val nextStepIds = nextStepIds(flow)
        val problems = mutableSetOf<String>()
        val visitedStepIds = mutableSetOf<String>()
        val stepIdsOnCurrentRoute = mutableSetOf<String>()

        fun findCycles(stepId: String) {
            if (!stepIdsOnCurrentRoute.add(stepId)) {
                problems += "transitions contain a cycle through '$stepId'; flows are forward-only"
                return
            }
            if (visitedStepIds.add(stepId)) nextStepIds[stepId].orEmpty().forEach(::findCycles)
            stepIdsOnCurrentRoute.remove(stepId)
        }
        findCycles(entryStepIds(flow).single())
        return problems.toList()
    }

    private fun validateAllStepsAreReachable(flow: Flow): List<String> {
        val nextStepIds = nextStepIds(flow)
        val reachedStepIds = mutableSetOf<String>()

        fun markReachable(stepId: String) {
            if (reachedStepIds.add(stepId)) nextStepIds[stepId].orEmpty().forEach(::markReachable)
        }
        markReachable(entryStepIds(flow).single())
        return (
            flow.steps.map {
                it.id
            } - reachedStepIds
        ).sorted().map { "step '$it' is not reachable from the entry step" }
    }

    private fun terminalStepIds(flow: Flow): Set<String> =
        flow.steps
            .filter {
                it.type in TERMINAL_STEP_TYPES
            }.map { it.id }
            .toSet()

    private fun entryStepIds(flow: Flow): Set<String> =
        flow.steps.map { it.id }.toSet() - flow.transitions.map { it.to }.toSet()

    private fun nextStepIds(flow: Flow): Map<String, List<String>> =
        flow.transitions.groupBy({
            it.from
        }, { it.to })
}
