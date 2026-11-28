package onboarding.bff.flow

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.treeToValue
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion

class FlowValidator {
    private val mapper = jacksonObjectMapper()
    private val flowSchema =
        SchemaRegistry
            .withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            .getSchema(FlowValidator::class.java.getResource("/flow.schema.json")!!.readText())

    fun validate(flowDocument: JsonNode): List<String> =
        validateAgainstFlowSchema(
            flowDocument,
        ).ifEmpty { validateGraph(mapper.treeToValue<FlowDefinition>(flowDocument)) }

    private fun validateAgainstFlowSchema(flowDocument: JsonNode): List<String> =
        flowSchema.validate(flowDocument).map { "${it.instanceLocation}: ${it.message}" }

    private fun validateGraph(flow: FlowDefinition): List<String> =
        validateStepsAndTransitions(flow)
            .ifEmpty { validateSingleEntryStep(flow) }
            .ifEmpty { validateNoCycles(flow) + validateAllStepsAreReachable(flow) }

    private fun validateStepsAndTransitions(flow: FlowDefinition): List<String> =
        buildList {
            addAll(this@FlowValidator.validateStepIdsAreUnique(flow))
            addAll(this@FlowValidator.validateTransitionsConnectExistingSteps(flow))
            addAll(this@FlowValidator.validateTerminalStepsHaveNoOutgoingTransition(flow))
            addAll(this@FlowValidator.validateOtherStepsHaveOutgoingTransition(flow))
        }

    private fun validateStepIdsAreUnique(flow: FlowDefinition): List<String> =
        flow.steps
            .groupBy { it.id }
            .filterValues { it.size > 1 }
            .keys
            .map { "duplicate step id '$it'" }

    private fun validateTransitionsConnectExistingSteps(flow: FlowDefinition): List<String> {
        val stepIds = flow.steps.map { it.id }.toSet()
        return flow.transitions.flatMap {
            listOfNotNull(
                "transition from '${it.from}' is not a step".takeIf { _ -> it.from !in stepIds },
                "transition to '${it.to}' is not a step".takeIf { _ -> it.to !in stepIds },
            )
        }
    }

    private fun validateTerminalStepsHaveNoOutgoingTransition(flow: FlowDefinition): List<String> {
        val terminalStepIds = terminalStepIds(flow)
        return flow.transitions
            .filter { it.from in terminalStepIds }
            .map { "terminal step '${it.from}' must not have outgoing transitions" }
    }

    private fun validateOtherStepsHaveOutgoingTransition(flow: FlowDefinition): List<String> {
        val stepIdsWithOutgoingTransition = flow.transitions.map { it.from }.toSet()
        return buildList {
            addAll(flow.steps.map { it.id })
            removeAll(stepIdsWithOutgoingTransition)
            removeAll(terminalStepIds(flow))
        }.sorted()
            .map { "step '$it' has no outgoing transition and is not a terminal step" }
    }

    private fun validateSingleEntryStep(flow: FlowDefinition): List<String> {
        val entryStepIds = entryStepIds(flow)
        return when {
            entryStepIds.isEmpty() -> listOf("no entry step: every step has an incoming transition")
            entryStepIds.size > 1 -> listOf("more than one entry step: ${entryStepIds.sorted().joinToString()}")
            else -> emptyList()
        }
    }

    private fun validateNoCycles(flow: FlowDefinition): List<String> {
        val nextStepIds = nextStepIds(flow)
        val problems = mutableSetOf<String>()
        val visitedStepIds = mutableSetOf<String>()
        val stepIdsOnCurrentRoute = mutableSetOf<String>()

        fun follow(stepId: String) {
            if (!stepIdsOnCurrentRoute.add(stepId)) {
                problems += "transitions contain a cycle through '$stepId'; flows are forward-only"
                return
            }
            if (visitedStepIds.add(stepId)) nextStepIds[stepId].orEmpty().forEach(::follow)
            stepIdsOnCurrentRoute.remove(stepId)
        }
        follow(entryStepIds(flow).single())
        return problems.toList()
    }

    private fun validateAllStepsAreReachable(flow: FlowDefinition): List<String> {
        val nextStepIds = nextStepIds(flow)
        val reachedStepIds = mutableSetOf<String>()

        fun reach(stepId: String) {
            if (reachedStepIds.add(stepId)) nextStepIds[stepId].orEmpty().forEach(::reach)
        }
        reach(entryStepIds(flow).single())
        return (
            flow.steps.map {
                it.id
            } - reachedStepIds
        ).sorted().map { "step '$it' is not reachable from the entry step" }
    }

    private fun terminalStepIds(flow: FlowDefinition): Set<String> =
        flow.steps
            .filter {
                it.type in TERMINAL_STEP_TYPES
            }.map { it.id }
            .toSet()

    private fun entryStepIds(flow: FlowDefinition): Set<String> =
        flow.steps.map { it.id }.toSet() - flow.transitions.map { it.to }.toSet()

    private fun nextStepIds(flow: FlowDefinition): Map<String, List<String>> =
        flow.transitions.groupBy({
            it.from
        }, { it.to })
}
