package onboarding.bff.steps

import com.fasterxml.jackson.databind.node.ObjectNode
import onboarding.bff.flow.StepDefinition

interface StepHandler {
    val stepType: String

    fun handle(
        step: StepDefinition,
        userInput: ObjectNode,
    )
}
