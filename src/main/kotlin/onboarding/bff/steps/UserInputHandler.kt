package onboarding.bff.steps

import com.fasterxml.jackson.databind.node.ObjectNode
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.flow.StepDefinition

@ApplicationScoped
class UserInputHandler : StepHandler {
    override val stepType = "USER_INPUT"

    override fun handle(
        step: StepDefinition,
        userInput: ObjectNode,
    ): StepResult = StepResult.Completed
}
