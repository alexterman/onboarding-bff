package onboarding.bff.flow

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.treeToValue
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion

/**
 * Structure is checked by `flow.schema.json` (the dialect is still an open decision; 2020-12 is used).
 * What a schema cannot express is checked here: references between steps and transitions, and forward-only flow.
 * Returns every problem found; empty means valid.
 */
class FlowValidator {
    private val mapper = jacksonObjectMapper()
    private val schema =
        SchemaRegistry
            .withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            .getSchema(FlowValidator::class.java.getResource("/flow.schema.json")!!.readText())

    fun validate(document: JsonNode): List<String> {
        val structure = schema.validate(document).map { "${it.instanceLocation}: ${it.message}" }
        return structure.ifEmpty { rules(mapper.treeToValue<FlowDefinition>(document)) }
    }

    private fun rules(flow: FlowDefinition): List<String> {
        val ids = flow.steps.map { it.id }
        val errors = mutableListOf<String>()
        ids.groupBy { it }.filterValues { it.size > 1 }.keys.forEach { errors += "duplicate step id '$it'" }
        flow.transitions.forEach {
            if (it.from !in ids) errors += "transition from '${it.from}' is not a step"
            if (it.to !in ids && it.to !in TERMINAL_OUTCOMES) errors += "transition to '${it.to}' is neither a step nor a terminal outcome"
        }
        return errors.ifEmpty { forwardOnly(flow, ids.toSet()) }
    }

    /** Exactly one entry step (no incoming transition), no cycles, and every step reachable from it. */
    private fun forwardOnly(
        flow: FlowDefinition,
        ids: Set<String>,
    ): List<String> {
        val entries = ids - flow.transitions.map { it.to }.toSet()
        if (entries.size != 1) {
            return listOf(
                if (entries.isEmpty()) "no entry step: every step has an incoming transition"
                else "more than one entry step: ${entries.sorted().joinToString()}",
            )
        }
        val next = flow.transitions.groupBy({ it.from }, { it.to })
        val errors = mutableSetOf<String>()
        val visited = mutableSetOf<String>()
        val onPath = mutableSetOf<String>()

        fun visit(step: String) {
            if (step !in ids) return
            if (!onPath.add(step)) {
                errors += "transitions contain a cycle through '$step'; flows are forward-only"
                return
            }
            if (visited.add(step)) next[step].orEmpty().forEach(::visit)
            onPath.remove(step)
        }
        visit(entries.single())
        (ids - visited).sorted().forEach { errors += "step '$it' is not reachable from the entry step" }
        return errors.toList()
    }
}
