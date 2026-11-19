package onboarding.bff.flow

import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class DuplicateFlowTypeLoadingShould {
    @Test
    fun `refuse two flows of the same type`() {
        val flowDocuments =
            mapOf(
                "flow_definitions#1" to flowJson("customer-onboarding.json"),
                "flow_definitions#2" to flowJson("customer-onboarding.json"),
            )

        assertThatThrownBy { FlowLoader().loadFlows(flowDocuments) }
            .hasMessageContaining("flow_definitions#2")
            .hasMessageContaining("flow type 'PERSONAL' is already defined; only one active version per type")
    }
}
