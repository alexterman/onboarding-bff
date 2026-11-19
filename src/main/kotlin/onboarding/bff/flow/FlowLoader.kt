package onboarding.bff.flow

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.treeToValue

class InvalidFlowException(message: String) : RuntimeException(message)

class FlowLoader(private val flowValidator: FlowValidator = FlowValidator()) {
    private val mapper = jacksonObjectMapper()

    fun loadFlows(flowDocuments: Map<String, String>): Map<String, FlowDefinition> {
        val allProblems = mutableListOf<String>()
        val flowsByType = mutableMapOf<String, FlowDefinition>()
        flowDocuments.forEach { (documentName, flowJson) ->
            val flowDocument =
                try {
                    mapper.readTree(flowJson)
                } catch (e: Exception) {
                    allProblems += "$documentName: not valid JSON"
                    return@forEach
                }
            val flowProblems = flowValidator.findProblems(flowDocument)
            allProblems += flowProblems.map { "$documentName: $it" }
            if (flowProblems.isEmpty()) {
                val flow = mapper.treeToValue<FlowDefinition>(flowDocument)
                if (flowsByType.putIfAbsent(flow.type, flow) != null) {
                    allProblems += "$documentName: flow type '${flow.type}' is already defined; only one active version per type"
                }
            }
        }
        if (allProblems.isNotEmpty()) throw InvalidFlowException("Invalid flow configuration:\n" + allProblems.joinToString("\n") { " - $it" })
        return flowsByType
    }
}
