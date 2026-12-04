package onboarding.bff.core.flow

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class ConditionalOnlyTransitionsResolvingShould {
    private val flow = jacksonObjectMapper().readValue<Flow>(flowJson("internal-step-with-conditions.json"))

    @Test
    fun `fail when the last completed step has only conditional transitions`() {
        // Given
        val history = listOf("phone", "risk")

        // When
        val resolving = { FlowResolver().resolveNextStep(flow, history) }

        // Then
        assertThatThrownBy { resolving() }
            .hasMessageContaining("has no unconditional transition from 'risk'")
    }
}
