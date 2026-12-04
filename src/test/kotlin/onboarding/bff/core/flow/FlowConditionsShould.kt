package onboarding.bff.core.flow

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.treeToValue
import onboarding.bff.core.exceptions.ConditionEvaluationException
import onboarding.bff.core.integrations.jsonExample
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class FlowConditionsShould {
    private val mapper = jacksonObjectMapper()

    @ParameterizedTest
    @ValueSource(
        strings = [
            "starts-with",
            "starts-with-other-prefix",
            "score-at-least",
            "score-below",
            "input-and-result-together",
            "any-element-matches",
            "result-of-an-earlier-step",
            "raw-response",
        ],
    )
    fun `decide a condition from the completed steps`(case: String) {
        // Given
        val example = jsonExample("conditions/$case.json")

        // When
        val decision = evaluate(example)

        // Then
        assertThat(decision).isEqualTo(example.get("expected").asBoolean())
    }

    @ParameterizedTest
    @ValueSource(strings = ["missing-result-field", "missing-stored-step", "response-not-kept"])
    fun `fail when the condition reads something that is not there`(case: String) {
        // Given
        val example = jsonExample("conditions/failing/$case.json")

        // When
        val evaluating = { evaluate(example) }

        // Then
        assertThatThrownBy { evaluating() }.isInstanceOf(ConditionEvaluationException::class.java)
    }

    private fun evaluate(example: JsonNode): Boolean {
        val program = FlowConditions.compile(example.get("condition").asText())
        val steps: List<CompletedStep> = mapper.treeToValue(example.get("steps"))

        return FlowConditions.evaluate(program, steps)
    }
}
