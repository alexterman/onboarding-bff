package onboarding.bff.core.flow

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.exc.ValueInstantiationException
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.treeToValue
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.exceptions.InvalidFlowException

@ApplicationScoped
class FlowParser {
    private val mapper = jacksonObjectMapper()
    private val flowSchema =
        SchemaRegistry
            .withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            .getSchema(FlowParser::class.java.getResource("/flow.schema.json")!!.readText())

    fun parseFlow(flowDocument: FlowDocument): Flow {
        val json = readJson(flowDocument)
        val schemaProblems = flowSchema.validate(json).map { "${it.instanceLocation}: ${it.message}" }
        if (schemaProblems.isNotEmpty()) throw invalidFlow(flowDocument, schemaProblems)
        return try {
            mapper.treeToValue<Flow>(json)
        } catch (e: ValueInstantiationException) {
            val invalid = e.cause as? InvalidFlowException ?: throw e
            throw invalidFlow(flowDocument, invalid.problems)
        }
    }

    private fun readJson(flowDocument: FlowDocument): JsonNode =
        try {
            mapper.readTree(flowDocument.json)
        } catch (e: Exception) {
            throw invalidFlow(flowDocument, listOf("not valid JSON"))
        }

    private fun invalidFlow(
        flowDocument: FlowDocument,
        problems: List<String>,
    ) = InvalidFlowException(problems.map { "${flowDocument.name}: $it" })
}
