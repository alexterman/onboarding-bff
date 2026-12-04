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
        // When
        val effectiveHistory = flowResolver.effectiveHistory(completedStepHistory)

        // Then
        assertThat(effectiveHistory).isEqualTo(expectedEffectiveHistory)
    }

    @Test
    fun `fail when the last completed step does not exist in the flow`() {
        // Given
        val history = listOf("phone", "ghost")

        // When
        val resolving = { flowResolver.resolveNextStep(flow, history) }

        // Then
        assertThatThrownBy { resolving() }
            .hasMessageContaining("has no unconditional transition from 'ghost'")
    }

    @Test
    fun `fail when the last completed step is a terminal step`() {
        // Given
        val history = listOf("phone", "address", "pin", "onboarding-completed")

        // When
        val resolving = { flowResolver.resolveNextStep(flow, history) }

        // Then
        assertThatThrownBy { resolving() }
            .hasMessageContaining("has no unconditional transition from 'onboarding-completed'")
    }

    companion object {
        @JvmStatic
        fun completedStepHistories(): Stream<Arguments> =
            Stream.of(
                arguments(emptyList<String>(), emptyList<String>()),
                arguments(listOf("phone"), listOf("phone")),
                arguments(listOf("phone", "address", "pin"), listOf("phone", "address", "pin")),
                arguments(listOf("phone", "phone"), listOf("phone")),
                arguments(listOf("phone", "address", "address"), listOf("phone", "address")),
                arguments(listOf("phone", "address", "pin", "address"), listOf("phone", "address")),
                arguments(listOf("phone", "address", "phone"), listOf("phone")),
                arguments(listOf("phone", "address", "phone", "address"), listOf("phone", "address")),
                arguments(
                    listOf(
                        "phone",
                        "address",
                        "pin",
                        "address",
                        "address",
                        "pin",
                        "address",
                        "phone",
                    ),
                    listOf("phone"),
                ),
                arguments(listOf("address", "phone"), listOf("address", "phone")),
                arguments(listOf("phone", "ghost", "address"), listOf("phone", "ghost", "address")),
                arguments(listOf("phone", "ghost", "phone"), listOf("phone")),
                arguments(listOf("ghost", "ghost"), listOf("ghost")),
            )
    }
}
