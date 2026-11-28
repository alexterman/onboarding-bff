package onboarding.bff.core.flow

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.stream.Stream

class ResubmittedStepHistoryResolvingShould {
    private val flow = jacksonObjectMapper().readValue<Flow>(flowJson("customer-onboarding.json"))
    private val flowResolver = FlowResolver()

    @ParameterizedTest
    @MethodSource("completedStepHistories")
    fun `keep only the steps completed before the last resubmitted step`(
        completedStepHistory: List<String>,
        expectedEffectiveHistory: List<String>,
    ) {
        assertThat(flowResolver.effectiveHistory(completedStepHistory)).isEqualTo(expectedEffectiveHistory)
    }

    @Test
    fun `fail when the last completed step does not exist in the flow`() {
        assertThatThrownBy { flowResolver.resolveNextStep(flow, listOf("phone", "ghost")) }
            .hasMessageContaining("has no unconditional transition from 'ghost'")
    }

    @Test
    fun `fail when the last completed step is a terminal step`() {
        val history = listOf("phone", "captcha", "initiate-otp", "confirm-otp", "onboarding-completed")

        assertThatThrownBy { flowResolver.resolveNextStep(flow, history) }
            .hasMessageContaining("has no unconditional transition from 'onboarding-completed'")
    }

    companion object {
        @JvmStatic
        fun completedStepHistories(): Stream<Arguments> =
            Stream.of(
                arguments(emptyList<String>(), emptyList<String>()),
                arguments(listOf("phone"), listOf("phone")),
                arguments(listOf("phone", "captcha", "initiate-otp"), listOf("phone", "captcha", "initiate-otp")),
                arguments(listOf("phone", "phone"), listOf("phone")),
                arguments(listOf("phone", "captcha", "captcha"), listOf("phone", "captcha")),
                arguments(listOf("phone", "captcha", "initiate-otp", "captcha"), listOf("phone", "captcha")),
                arguments(listOf("phone", "captcha", "phone"), listOf("phone")),
                arguments(listOf("phone", "captcha", "phone", "captcha"), listOf("phone", "captcha")),
                arguments(
                    listOf(
                        "phone",
                        "captcha",
                        "initiate-otp",
                        "captcha",
                        "captcha",
                        "initiate-otp",
                        "captcha",
                        "phone",
                    ),
                    listOf("phone"),
                ),
                arguments(listOf("captcha", "phone"), listOf("captcha", "phone")),
                arguments(listOf("phone", "ghost", "captcha"), listOf("phone", "ghost", "captcha")),
                arguments(listOf("phone", "ghost", "phone"), listOf("phone")),
                arguments(listOf("ghost", "ghost"), listOf("ghost")),
            )
    }
}
