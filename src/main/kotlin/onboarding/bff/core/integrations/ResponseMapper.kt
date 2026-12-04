package onboarding.bff.core.integrations

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.IntNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.jayway.jsonpath.Configuration
import com.jayway.jsonpath.InvalidPathException
import com.jayway.jsonpath.JsonPath
import com.jayway.jsonpath.PathNotFoundException
import com.jayway.jsonpath.spi.json.JacksonJsonNodeJsonProvider
import com.jayway.jsonpath.spi.mapper.JacksonMappingProvider
import onboarding.bff.core.exceptions.PermanentIntegrationFailureException
import onboarding.bff.core.flow.ResponseRule
import onboarding.bff.integrations.rest.RestAnswer

private val SOURCES = setOf("body", "header", "status", "text", "template")
private val SOURCE_KEYS = setOf("from", "path", "name", "value", "optional", "default")

internal object ResponseMapper {
    private val mapper = jacksonObjectMapper()
    private val configuration =
        Configuration
            .builder()
            .jsonProvider(JacksonJsonNodeJsonProvider())
            .mappingProvider(JacksonMappingProvider())
            .build()
    private val reference = Regex("""\$\{(body|header|status|text)(?::([^}]*))?}""")
    private val exactStatus = Regex("^[1-5]\\d\\d$")
    private val statusClass = Regex("^[1-5]xx$")

    fun findRule(
        rules: List<ResponseRule>,
        status: Int,
    ): ResponseRule? =
        rules.firstOrNull { status.toString() in it.status }
            ?: rules.firstOrNull { "${status / 100}xx" in it.status }

    fun pick(
        answer: RestAnswer,
        rule: ResponseRule,
    ): ObjectNode = mapObject(rule.map, AnswerView(answer))

    fun findProblems(
        stepId: String,
        rules: List<ResponseRule>,
    ): List<String> {
        val statuses = rules.flatMap { it.status }
        val problems = mutableListOf<String>()
        statuses
            .filterNot { exactStatus.matches(it) || statusClass.matches(it) }
            .forEach { problems += "step '$stepId': '$it' is not a status code or a class such as 4xx" }
        statuses
            .groupBy { it }
            .filterValues { it.size > 1 }
            .keys
            .forEach { problems += "step '$stepId': status '$it' is in more than one response rule" }
        rules.forEachIndexed { index, rule ->
            findObjectProblems(rule.map).forEach { problems += "step '$stepId': response rule ${index + 1}: $it" }
        }

        return problems
    }

    private fun mapObject(
        template: JsonNode,
        answer: AnswerView,
    ): ObjectNode {
        val mapped = JsonNodeFactory.instance.objectNode()
        template.properties().forEach { (name, value) ->
            mapValue(value, answer)?.let { mapped.set<JsonNode>(name, it) }
        }

        return mapped
    }

    private fun mapValue(
        value: JsonNode,
        answer: AnswerView,
    ): JsonNode? =
        when {
            value.isObject && value.has("from") -> mapSource(value, answer)
            value.isObject -> mapObject(value, answer)
            value.isArray -> mapArray(value, answer)
            else -> value
        }

    private fun mapArray(
        value: JsonNode,
        answer: AnswerView,
    ): ArrayNode {
        val mapped = JsonNodeFactory.instance.arrayNode()
        value.forEach { element -> mapValue(element, answer)?.let { mapped.add(it) } }

        return mapped
    }

    private fun mapSource(
        source: JsonNode,
        answer: AnswerView,
    ): JsonNode? {
        val found = read(source, answer)

        return when {
            found != null -> found
            source.has("default") -> source.get("default")
            source.path("optional").asBoolean(false) -> null
            else -> throw PermanentIntegrationFailureException("the answer has no ${describe(source)}")
        }
    }

    private fun read(
        source: JsonNode,
        answer: AnswerView,
    ): JsonNode? =
        when (source.path("from").asText()) {
            "body" -> answer.bodyValue(source.path("path").asText())
            "header" -> answer.header(source.path("name").asText())?.let { TextNode(it) }
            "status" -> IntNode(answer.status)
            "text" -> TextNode(answer.text)
            else -> render(source.path("value").asText(), answer)?.let { TextNode(it) }
        }

    private fun render(
        template: String,
        answer: AnswerView,
    ): String? {
        var missing = false
        val rendered =
            reference.replace(template) { match ->
                val found = read(referenceSource(match.groupValues[1], match.groupValues[2]), answer)
                if (found == null) missing = true
                if (found?.isTextual == true) found.asText() else found?.toString().orEmpty()
            }

        return if (missing) null else rendered
    }

    private fun referenceSource(
        from: String,
        argument: String,
    ): JsonNode {
        val source = JsonNodeFactory.instance.objectNode().put("from", from)
        if (from == "body") source.put("path", argument)
        if (from == "header") source.put("name", argument)

        return source
    }

    private fun describe(source: JsonNode): String =
        when (source.path("from").asText()) {
            "body" -> "'${source.path("path").asText()}' in its body"
            "header" -> "header '${source.path("name").asText()}'"
            "template" -> "value for the template '${source.path("value").asText()}'"
            else -> "'${source.path("from").asText()}'"
        }

    private fun findObjectProblems(template: JsonNode): List<String> =
        template.properties().flatMap { (name, value) -> findValueProblems(name, value) }

    private fun findValueProblems(
        name: String,
        value: JsonNode,
    ): List<String> =
        when {
            value.isObject && value.has("from") -> findSourceProblems(name, value)
            value.isObject -> findObjectProblems(value)
            value.isArray -> value.flatMap { findValueProblems(name, it) }
            else -> emptyList()
        }

    private fun findSourceProblems(
        name: String,
        source: JsonNode,
    ): List<String> {
        val from = source.get("from").asText()
        val unknownKeys =
            source
                .fieldNames()
                .asSequence()
                .filterNot {
                    it in SOURCE_KEYS
                }.map { "'$name' has an unknown key '$it'" }
        val optionalProblem =
            "'$name': optional must be true or false".takeIf {
                source.has("optional") &&
                    !source.get("optional").isBoolean
            }
        val sourceProblems =
            when {
                from !in SOURCES -> {
                    listOf("'$name': '$from' is not one of ${SOURCES.joinToString()}")
                }

                from == "body" -> {
                    findPathProblems(name, source.path("path").asText().takeIf { source.has("path") })
                }

                from == "header" -> {
                    listOfNotNull(
                        "'$name': a header source needs a name".takeIf { !source.path("name").isTextual },
                    )
                }

                from == "template" -> {
                    findTemplateProblems(name, source)
                }

                else -> {
                    emptyList()
                }
            }

        return unknownKeys.toList() + listOfNotNull(optionalProblem) + sourceProblems
    }

    private fun findTemplateProblems(
        name: String,
        source: JsonNode,
    ): List<String> {
        if (!source.path("value").isTextual) return listOf("'$name': a template source needs a value")

        return reference
            .findAll(source.get("value").asText())
            .filter { it.groupValues[1] == "body" }
            .flatMap { findPathProblems(name, it.groupValues[2]) }
            .toList()
    }

    private fun findPathProblems(
        name: String,
        path: String?,
    ): List<String> {
        if (path == null) return listOf("'$name': a body source needs a path")

        return try {
            require(path.startsWith("$"))
            JsonPath.compile(path)
            emptyList()
        } catch (e: IllegalArgumentException) {
            listOf("'$name': '$path' is not a valid JSONPath")
        } catch (e: InvalidPathException) {
            listOf("'$name': '$path' is not a valid JSONPath")
        }
    }

    private class AnswerView(
        answer: RestAnswer,
    ) {
        val status = answer.status
        val text = answer.body
        private val headers = answer.headers
        private val json: JsonNode? =
            try {
                mapper.readTree(answer.body).takeUnless { it == null || it.isMissingNode }
            } catch (e: JsonProcessingException) {
                null
            }

        fun header(name: String): String? = headers[name.lowercase()]

        fun bodyValue(path: String): JsonNode? =
            try {
                json?.let { JsonPath.using(configuration).parse(it).read<JsonNode>(path) }?.takeUnless { it.isNull }
            } catch (e: PathNotFoundException) {
                null
            }
    }
}
