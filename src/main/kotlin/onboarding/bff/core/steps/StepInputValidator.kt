package onboarding.bff.core.steps

import com.fasterxml.jackson.databind.node.ObjectNode
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.exceptions.InvalidInputException
import onboarding.bff.core.flow.StepDefinition

private val logger = KotlinLogging.logger {}

@ApplicationScoped
class StepInputValidator {
    private val schemaRegistry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)

    fun validate(
        step: StepDefinition,
        userInput: ObjectNode,
    ) {
        logger.debug { "validate [stepId: ${step.id}, inputFields: ${userInput.fieldNames().asSequence().toList()}]" }
        val violations = schemaRegistry.getSchema(step.schema).validate(userInput)
        logger.debug { "validate returns violations ${violations.map { "${it.instanceLocation} ${it.keyword}" }}" }
        if (violations.isNotEmpty()) throw InvalidInputException(step.id)
    }
}
