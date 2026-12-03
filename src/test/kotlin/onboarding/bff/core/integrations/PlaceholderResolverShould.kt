package onboarding.bff.core.integrations

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PlaceholderResolverShould {
    private val mapper = jacksonObjectMapper()
    private val values = mapOf("name" to "Alex", "env.TOKEN" to "secret")

    private fun json(text: String) = mapper.readTree(text.replace('#', '$'))

    @Test
    fun `list every name in a text, dotted names included`() {
        assertThat(PlaceholderResolver.names("\${name} and \${env.TOKEN} and \${name}"))
            .containsExactly("name", "env.TOKEN", "name")
        assertThat(PlaceholderResolver.names("nothing here")).isEmpty()
    }

    @Test
    fun `list the names in nested objects and arrays, ignoring other values`() {
        val template = json("""{"a": "#{name}", "b": [{"c": "#{env.TOKEN}"}, 1, true, null]}""")

        assertThat(PlaceholderResolver.names(template)).containsExactly("name", "env.TOKEN")
    }

    @Test
    fun `replace names at any depth and keep other values as they are`() {
        val template = json("""{"a": "#{name}", "b": [{"c": "x-#{name}"}, 1, true, null]}""")

        val rendered = PlaceholderResolver.render(template) { values.getValue(it) }

        assertThat(rendered).isEqualTo(mapper.readTree("""{"a": "Alex", "b": [{"c": "x-Alex"}, 1, true, null]}"""))
    }
}
