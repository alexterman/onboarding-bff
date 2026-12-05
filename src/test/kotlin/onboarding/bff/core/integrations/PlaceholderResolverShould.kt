package onboarding.bff.core.integrations

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.treeToValue
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class PlaceholderResolverShould {
    private val mapper = jacksonObjectMapper()

    @ParameterizedTest
    @ValueSource(
        strings = [
            "names-in-a-text",
            "no-names",
            "nested-objects-and-arrays",
            "dotted-names-in-nested-values",
            "names-with-hyphens",
        ],
    )
    fun `list the names of a template and replace them, keeping other values as they are`(case: String) {
        // Given
        val example = jsonExample("placeholders/$case.json")
        val values: Map<String, String> = mapper.treeToValue(example.get("values"))
        val expectedNames: List<String> = mapper.treeToValue(example.get("names"))

        // When
        val names = PlaceholderResolver.names(example.get("template"))
        val rendered = PlaceholderResolver.render(example.get("template")) { values.getValue(it) }

        // Then
        assertThat(names).isEqualTo(expectedNames)
        assertThat(rendered).isEqualTo(example.get("rendered"))
    }
}
