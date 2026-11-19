package onboarding.bff.flow

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class ConditionalOnlyTransitionsResolvingShould {
    private val flow = jacksonObjectMapper().readValue<FlowDefinition>(flowJson("internal-step-with-conditions.json"))

    @Test
    fun `fail when the last completed step has only conditional transitions`() {
        assertThatThrownBy { FlowResolver().resolveNextStep(flow, listOf("phone", "risk")) }
            .hasMessageContaining("has no unconditional transition from 'risk'")
    }
}
