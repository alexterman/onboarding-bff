package onboarding.bff.flow

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class FlowLoaderShould {
    private val loader = FlowLoader()

    @Test
    fun `load flows keyed by type`() {
        val flows =
            loader.load(
                mapOf(
                    "customer" to flowJson("customer-onboarding.json"),
                    "business" to flowJson("business-onboarding.json"),
                ),
            )

        assertThat(flows).containsOnlyKeys("PERSONAL", "BUSINESS")
        assertThat(flows["PERSONAL"]!!.steps.map { it.id }).containsExactly("phone", "captcha", "initiate-otp", "confirm-otp")
    }

    @Test
    fun `load nothing when there are no flows`() {
        assertThat(loader.load(emptyMap())).isEmpty()
    }

    @Test
    fun `fail naming the document when a flow is invalid`() {
        assertThatThrownBy { loader.load(mapOf("flow_definitions#7" to flowJson("invalid/unknown-start-step.json"))) }
            .hasMessageContaining("flow_definitions#7")
            .hasMessageContaining("startStep 'nope' is not a step")
    }

    @Test
    fun `fail on an unknown property`() {
        assertThatThrownBy { loader.load(mapOf("typo" to flowJson("invalid/unknown-property.json"))) }
            .hasMessageContaining("typo")
            .hasMessageContaining("verzion")
    }

    @Test
    fun `fail when two flows share a type`() {
        val documents = mapOf("one" to flowJson("customer-onboarding.json"), "two" to flowJson("customer-onboarding.json"))

        assertThatThrownBy { loader.load(documents) }.hasMessageContaining("only one active version per type")
    }
}
