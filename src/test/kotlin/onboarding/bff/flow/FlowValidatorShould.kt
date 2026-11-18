package onboarding.bff.flow

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class FlowValidatorShould {
    private val validator = FlowValidator()
    private val mapper = jacksonObjectMapper()

    private fun errors(name: String) = validator.validate(mapper.readTree(flowJson(name)))

    @Test
    fun `accept the customer onboarding flow`() {
        assertThat(errors("customer-onboarding.json")).isEmpty()
    }

    @Test
    fun `accept an internal step without a schema and conditional transitions`() {
        assertThat(errors("internal-step-with-conditions.json")).isEmpty()
    }

    @Test
    fun `reject an unknown property`() {
        assertThat(errors("invalid/unknown-property.json")).isNotEmpty()
    }

    @Test
    fun `reject a user input step without a schema`() {
        assertThat(errors("invalid/user-input-without-schema.json")).isNotEmpty()
    }

    @Test
    fun `reject a step schema that is not a valid JSON Schema`() {
        assertThat(errors("invalid/invalid-step-schema.json")).isNotEmpty()
    }

    @Test
    fun `reject duplicate step ids`() {
        assertThat(errors("invalid/duplicate-step-ids.json")).contains("duplicate step id 'phone'")
    }

    @Test
    fun `reject more than one entry step`() {
        assertThat(errors("invalid/multiple-entry-steps.json")).contains("more than one entry step: email, phone")
    }

    @Test
    fun `reject a flow where every step has an incoming transition`() {
        assertThat(errors("invalid/no-entry-step.json")).contains("no entry step: every step has an incoming transition")
    }

    @Test
    fun `reject a transition to an unknown target`() {
        assertThat(errors("invalid/unknown-transition-target.json")).anyMatch { it.startsWith("transition to 'nowhere'") }
    }

    @Test
    fun `reject a backward transition that creates a cycle`() {
        assertThat(errors("invalid/backward-transition-cycle.json")).anyMatch { it.contains("cycle") }
    }

    @Test
    fun `reject a step that is not reachable from the start step`() {
        assertThat(errors("invalid/unreachable-step.json")).contains("step 'code' is not reachable from the entry step")
    }
}
