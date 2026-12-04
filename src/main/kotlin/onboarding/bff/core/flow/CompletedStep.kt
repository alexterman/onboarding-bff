package onboarding.bff.core.flow

import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode

data class CompletedStep(
    val stepId: String,
    val input: ObjectNode = JsonNodeFactory.instance.objectNode(),
    val result: ObjectNode? = null,
    val response: ObjectNode? = null,
)
