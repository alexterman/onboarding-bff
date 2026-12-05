package onboarding.bff.core.integrations

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.treeToValue
import onboarding.bff.core.exceptions.IntegrationUnavailableException
import onboarding.bff.core.flow.ResponseRule
import onboarding.bff.integrations.rest.RestAnswer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class ResponseMapperShould {
    private val mapper = jacksonObjectMapper()

    @ParameterizedTest
    @ValueSource(
        strings = [
            "body-paths",
            "status-header-and-text",
            "template",
            "optional-and-default",
            "plain-values-and-nesting",
            "body-that-is-not-json",
            "no-content-with-a-header",
        ],
    )
    fun `map an answer the way the case describes`(case: String) {
        // Given
        val example = jsonExample("mapping/$case.json")

        // When
        val picked = ResponseMapper.pick(toAnswer(example), toRule(example))

        // Then
        assertThat(picked).isEqualTo(example.get("expected"))
    }

    @ParameterizedTest
    @ValueSource(strings = ["missing-body-value", "missing-header"])
    fun `fail when a required value is missing, and say what is missing`(case: String) {
        // Given
        val example = jsonExample("mapping/failing/$case.json")

        // When
        val mapping = {
            ResponseMapper.pick(toAnswer(example), toRule(example))
            Unit
        }

        // Then
        assertThatThrownBy(mapping)
            .isInstanceOf(IntegrationUnavailableException::class.java)
            .hasMessageContaining(example.get("message").asText())
    }

    @ParameterizedTest
    @CsvSource("404, 1", "409, 1", "400, 0", "200, 2", "500, -1", "201, -1")
    fun `choose the rule by the exact status first, then by its class`(
        status: Int,
        expectedIndex: Int,
    ) {
        // Given
        val rules: List<ResponseRule> = mapper.treeToValue(jsonExample("mapping/status-rules.json").get("rules"))

        // When
        val rule = ResponseMapper.findRule(rules, status)

        // Then
        assertThat(rule).isSameAs(rules.getOrNull(expectedIndex))
    }

    @ParameterizedTest
    @ValueSource(strings = ["statuses", "sources"])
    fun `report the rules that cannot work`(case: String) {
        // Given
        val example = jsonExample("mapping/problems/$case.json")
        val rules: List<ResponseRule> = mapper.treeToValue(example.get("rules"))
        val expected = example.get("problems")?.map { it.asText() }
        val expectedParts = example.get("contains")?.map { it.asText() }

        // When
        val problems = ResponseMapper.findProblems("step 'done'", rules)

        // Then
        expected?.let { assertThat(problems).containsExactlyInAnyOrderElementsOf(it) }
        expectedParts?.let {
            assertThat(problems).hasSize(example.get("count").asInt()).allMatch { p -> p.startsWith("step 'done'") }
            assertThat(problems.joinToString("\n")).contains(*it.toTypedArray())
        }
    }

    private fun toAnswer(example: JsonNode): RestAnswer {
        val answer = example.get("answer")
        val headers: Map<String, String> = mapper.treeToValue(answer.get("headers"))
        val text = if (answer.has("body")) answer.get("body").toString() else answer.get("text").asText()

        return RestAnswer(answer.get("status").asInt(), headers, text)
    }

    private fun toRule(example: JsonNode): ResponseRule = ResponseRule(listOf("200"), example.get("map") as ObjectNode)
}
