package onboarding.bff.core.steps

import com.fasterxml.jackson.databind.node.ObjectNode
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.exceptions.InvalidInputException
import onboarding.bff.core.flow.StepDefinition

@ApplicationScoped
class UserInputHandler : StepHandler {
    override val stepType = "USER_INPUT"

    private val schemaRegistry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)

    override fun handle(
        step: StepDefinition,
        userInput: ObjectNode,
    ) {
        val violations = schemaRegistry.getSchema(step.schema).validate(userInput)
        if (violations.isNotEmpty()) throw InvalidInputException(step.id)
    }
}
