package onboarding.bff.steps

import com.fasterxml.jackson.databind.node.ObjectNode
import onboarding.bff.flow.StepDefinition

sealed interface StepResult {
    data object Completed : StepResult
}

interface StepHandler {
    val stepType: String

    fun handle(
        step: StepDefinition,
        userInput: ObjectNode,
    ): StepResult
}
