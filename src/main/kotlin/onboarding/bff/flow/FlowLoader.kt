package onboarding.bff.flow

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.treeToValue

class InvalidFlowException(message: String) : RuntimeException(message)

/** Parses and validates flow documents; throws [InvalidFlowException] listing every problem. */
class FlowLoader(private val validator: FlowValidator = FlowValidator()) {
    private val mapper = jacksonObjectMapper()

    /** [documents] maps a label (used in error messages) to the flow JSON. Returns flows keyed by type. */
    fun load(documents: Map<String, String>): Map<String, FlowDefinition> {
        val errors = mutableListOf<String>()
        val flows = mutableMapOf<String, FlowDefinition>()
        documents.forEach { (label, json) ->
            val document =
                try {
                    mapper.readTree(json)
                } catch (e: Exception) {
                    errors += "$label: not valid JSON"
                    return@forEach
                }
            val problems = validator.validate(document)
            errors += problems.map { "$label: $it" }
            if (problems.isEmpty()) {
                val flow = mapper.treeToValue<FlowDefinition>(document)
                if (flows.putIfAbsent(flow.type, flow) != null) {
                    errors += "$label: flow type '${flow.type}' is already defined; only one active version per type"
                }
            }
        }
        if (errors.isNotEmpty()) throw InvalidFlowException("Invalid flow configuration:\n" + errors.joinToString("\n") { " - $it" })
        return flows
    }
}
