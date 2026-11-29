package onboarding.bff.core.steps

import com.fasterxml.jackson.databind.node.ObjectNode
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.persistence.StepSubmission
import onboarding.bff.persistence.SubmissionStatus

@ApplicationScoped
class UserInputHandler(
    private val inputValidator: StepInputValidator,
) : StepHandler {
    override val stepType = "USER_INPUT"

    override fun handle(
        step: StepDefinition,
        userInput: ObjectNode,
    ): StepSubmission {
        inputValidator.validate(step, userInput)
        return StepSubmission(step.id, SubmissionStatus.COMPLETED, userInput)
    }
}
