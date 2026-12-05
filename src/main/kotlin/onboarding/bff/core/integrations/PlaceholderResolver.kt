package onboarding.bff.core.integrations

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode

internal object PlaceholderResolver {
    private val placeholder = Regex("""\$\{([\w.-]+)}""")

    fun names(text: String): List<String> = placeholder.findAll(text).map { it.groupValues[1] }.toList()

    fun names(template: JsonNode): List<String> =
        when {
            template.isTextual -> names(template.asText())
            template.isContainerNode -> template.flatMap { names(it) }
            else -> emptyList()
        }

    fun render(
        text: String,
        resolve: (String) -> String,
    ): String = placeholder.replace(text) { resolve(it.groupValues[1]) }

    fun render(
        template: JsonNode,
        resolve: (String) -> String,
    ): JsonNode =
        when {
            template.isTextual -> TextNode(render(template.asText(), resolve))
            template.isObject -> renderObject(template, resolve)
            template.isArray -> renderArray(template, resolve)
            else -> template
        }

    private fun renderObject(
        template: JsonNode,
        resolve: (String) -> String,
    ): ObjectNode {
        val rendered = JsonNodeFactory.instance.objectNode()
        template.properties().forEach { (name, value) -> rendered.set<JsonNode>(name, render(value, resolve)) }

        return rendered
    }

    private fun renderArray(
        template: JsonNode,
        resolve: (String) -> String,
    ): ArrayNode {
        val rendered = JsonNodeFactory.instance.arrayNode()
        template.forEach { rendered.add(render(it, resolve)) }

        return rendered
    }
}
