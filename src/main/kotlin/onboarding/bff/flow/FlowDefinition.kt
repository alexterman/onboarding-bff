package onboarding.bff.flow

import com.fasterxml.jackson.databind.node.ObjectNode

/** Versioned flow loaded from JSON. Its structure is guaranteed by `flow.schema.json` before it is mapped. */
data class FlowDefinition(
    val id: String,
    val type: String,
    val version: Int,
    val startStep: String,
    val steps: List<StepDefinition>,
    val transitions: List<Transition>,
)

data class StepDefinition(
    val id: String,
    val type: String,
    val schema: ObjectNode? = null,
    val integration: ObjectNode? = null,
    val challengeType: String? = null,
    val provider: String? = null,
    val config: ObjectNode? = null,
    val maxAttempts: Int? = null,
    val timeoutSeconds: Int? = null,
)

data class Transition(
    val from: String,
    val to: String,
    val `when`: String? = null,
)

/** Terminal outcomes are transition targets, not steps. */
val TERMINAL_OUTCOMES = setOf("COMPLETE_ONBOARDING", "REJECT_ONBOARDING")
