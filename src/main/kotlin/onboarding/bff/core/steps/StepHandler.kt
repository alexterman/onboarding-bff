package onboarding.bff.core.steps

import com.fasterxml.jackson.databind.node.ObjectNode
import onboarding.bff.core.flow.StepDefinition

interface StepHandler {
    val stepType: String

    fun handle(
        step: StepDefinition,
        userInput: ObjectNode,
    )
}
