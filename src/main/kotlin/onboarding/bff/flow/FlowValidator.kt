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

    fun findProblems(flowDocument: JsonNode): List<String> {
        val structureProblems = flowSchema.validate(flowDocument).map { "${it.instanceLocation}: ${it.message}" }
        return structureProblems.ifEmpty { findStepAndTransitionProblems(mapper.treeToValue<FlowDefinition>(flowDocument)) }
    }

    private fun findStepAndTransitionProblems(flow: FlowDefinition): List<String> {
        val stepIds = flow.steps.map { it.id }
        val terminalStepIds = flow.steps.filter { it.type in TERMINAL_STEP_TYPES }.map { it.id }
        val problems = mutableListOf<String>()
        stepIds.groupBy { it }.filterValues { it.size > 1 }.keys.forEach { problems += "duplicate step id '$it'" }
        flow.transitions.forEach {
            if (it.from !in stepIds) problems += "transition from '${it.from}' is not a step"
            if (it.to !in stepIds) problems += "transition to '${it.to}' is not a step"
            if (it.from in terminalStepIds) problems += "terminal step '${it.from}' must not have outgoing transitions"
        }
        val stepIdsWithOutgoingTransition = flow.transitions.map { it.from }.toSet()
        (stepIds - stepIdsWithOutgoingTransition - terminalStepIds.toSet()).sorted()
            .forEach { problems += "step '$it' has no outgoing transition and is not a terminal step" }
        return problems.ifEmpty { findRoutingProblems(flow, stepIds.toSet()) }
    }

    private fun findRoutingProblems(
        flow: FlowDefinition,
        stepIds: Set<String>,
    ): List<String> {
        val entryStepIds = stepIds - flow.transitions.map { it.to }.toSet()
        if (entryStepIds.size != 1) {
            return listOf(
                if (entryStepIds.isEmpty()) "no entry step: every step has an incoming transition"
                else "more than one entry step: ${entryStepIds.sorted().joinToString()}",
            )
        }
        val nextStepIds = flow.transitions.groupBy({ it.from }, { it.to })
        val problems = mutableSetOf<String>()
        val reachedStepIds = mutableSetOf<String>()
        val stepIdsOnCurrentRoute = mutableSetOf<String>()

        fun follow(stepId: String) {
            if (stepId !in stepIds) return
            if (!stepIdsOnCurrentRoute.add(stepId)) {
                problems += "transitions contain a cycle through '$stepId'; flows are forward-only"
                return
            }
            if (reachedStepIds.add(stepId)) nextStepIds[stepId].orEmpty().forEach(::follow)
            stepIdsOnCurrentRoute.remove(stepId)
        }
        follow(entryStepIds.single())
        (stepIds - reachedStepIds).sorted().forEach { problems += "step '$it' is not reachable from the entry step" }
        return problems.toList()
    }
}
