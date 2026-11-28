package onboarding.bff.flow

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.treeToValue

class InvalidFlowException(
    message: String,
) : RuntimeException(message)

class FlowLoader(
    private val flowValidator: FlowValidator = FlowValidator(),
) {
    private val mapper = jacksonObjectMapper()

    fun parseFlow(
        documentName: String,
        flowJson: String,
    ): FlowDefinition {
        val flowDocument =
            try {
                mapper.readTree(flowJson)
            } catch (e: Exception) {
                throw invalidFlow(documentName, listOf("not valid JSON"))
            }
        val problems = flowValidator.validate(flowDocument)
        if (problems.isNotEmpty()) throw invalidFlow(documentName, problems)
        return mapper.treeToValue<FlowDefinition>(flowDocument)
    }

    private fun invalidFlow(
        documentName: String,
        problems: List<String>,
    ) = InvalidFlowException("Invalid flow configuration:\n" + problems.joinToString("\n") { " - $documentName: $it" })
}
