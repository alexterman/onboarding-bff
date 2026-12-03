package onboarding.bff.core.integrations

import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import onboarding.bff.core.exceptions.IntegrationUnavailableException
import onboarding.bff.core.flow.ResponseRule
import onboarding.bff.integrations.rest.RestAnswer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class ResponseMapperShould {
    private val mapper = jacksonObjectMapper()
    private val body =
        """{"id": 42, "user": {"name": "Alex", "nick": null},
            "items": [{"id": "a", "on": false}, {"id": "b", "on": true}]}"""

    private fun answer(
        text: String = body,
        status: Int = 200,
        headers: Map<String, String> = mapOf("x-code" to "C42"),
    ) = RestAnswer(status, headers, text)

    private fun pick(
        map: String,
        answer: RestAnswer = answer(),
    ): ObjectNode = ResponseMapper.pick(answer, ResponseRule(listOf("200"), mapper.readTree(map) as ObjectNode))

    private fun json(text: String) = mapper.readTree(text)

    @Test
    fun `copy body fields by JSONPath, with brackets, filters and wildcards`() {
        val picked =
            pick(
                """{"top": {"from": "body", "path": "$.id"}, "nested": {"from": "body", "path": "$.user.name"},
                    "second": {"from": "body", "path": "$.items[1].id"},
                    "active": {"from": "body", "path": "$.items[?(@.on == true)].id"},
                    "all": {"from": "body", "path": "$.items[*].id"}}""",
            )

        assertThat(picked).isEqualTo(
            json("""{"top": 42, "nested": "Alex", "second": "b", "active": ["b"], "all": ["a", "b"]}"""),
        )
    }

    @Test
    fun `copy the status, a header by any case, and the raw text`() {
        val picked =
            pick(
                """{"status": {"from": "status"}, "code": {"from": "header", "name": "X-CODE"}, "text": {"from": "text"}}""",
                answer(text = "plain", status = 404),
            )

        assertThat(picked).isEqualTo(json("""{"status": 404, "code": "C42", "text": "plain"}"""))
    }

    @Test
    fun `mix several values into one text`() {
        val picked =
            pick(
                """{"link": {"from": "template", "value": "/accounts/${'$'}{body:$.id}?from=${'$'}{header:x-code}&s=${'$'}{status}"}}""",
            )

        assertThat(picked.get("link").asText()).isEqualTo("/accounts/42?from=C42&s=200")
    }

    @Test
    fun `leave a field out or use its default when the value is missing or null`() {
        val picked =
            pick(
                """{"gone": {"from": "body", "path": "$.nothing", "optional": true},
                    "nick": {"from": "body", "path": "$.user.nick", "optional": true},
                    "tier": {"from": "body", "path": "$.user.nick", "default": "basic"},
                    "text": {"from": "template", "value": "${'$'}{header:absent}", "default": "none"}}""",
            )

        assertThat(picked).isEqualTo(json("""{"tier": "basic", "text": "none"}"""))
    }

    @Test
    fun `fail when a required value is missing, and say what is missing`() {
        assertThatThrownBy { pick("""{"email": {"from": "body", "path": "$.user.email"}}""") }
            .isInstanceOf(IntegrationUnavailableException::class.java)
            .hasMessageContaining("$.user.email")
        assertThatThrownBy { pick("""{"x": {"from": "header", "name": "Location"}}""") }
            .hasMessageContaining("Location")
    }

    @Test
    fun `treat a body that is not JSON as missing while text and headers still work`() {
        val html = answer(text = "<html>down</html>")

        assertThat(pick("""{"a": {"from": "body", "path": "$.id", "optional": true}}""", html)).isEmpty()
        assertThat(pick("""{"t": {"from": "text"}, "c": {"from": "header", "name": "x-code"}}""", html))
            .isEqualTo(json("""{"t": "<html>down</html>", "c": "C42"}"""))
        assertThat(pick("""{"c": {"from": "header", "name": "x-code"}}""", answer(text = "", status = 204)))
            .isEqualTo(json("""{"c": "C42"}"""))
    }

    @Test
    fun `copy plain values as written and map inside nested objects and arrays`() {
        val picked =
            pick(
                """{"call": {"method": "GET", "url": {"from": "body", "path": "$.user.name"}}, "count": 3,
                    "list": ["fixed", {"from": "body", "path": "$.id"}]}""",
            )

        assertThat(picked).isEqualTo(
            json("""{"call": {"method": "GET", "url": "Alex"}, "count": 3, "list": ["fixed", 42]}"""),
        )
    }

    @Test
    fun `choose the rule by the exact status first, then by its class`() {
        val rules =
            listOf(
                ResponseRule(listOf("4xx"), mapper.createObjectNode()),
                ResponseRule(listOf("404", "409"), mapper.createObjectNode()),
                ResponseRule(listOf("200"), mapper.createObjectNode()),
            )

        assertThat(ResponseMapper.findRule(rules, 404)).isSameAs(rules[1])
        assertThat(ResponseMapper.findRule(rules, 400)).isSameAs(rules[0])
        assertThat(ResponseMapper.findRule(rules, 200)).isSameAs(rules[2])
        assertThat(ResponseMapper.findRule(rules, 500)).isNull()
        assertThat(ResponseMapper.findRule(rules, 201)).isNull()
    }

    @Test
    fun `report invalid statuses and overlapping rules`() {
        val rules =
            listOf(
                ResponseRule(listOf("200", "2xx", "ok"), mapper.createObjectNode()),
                ResponseRule(listOf("200"), mapper.createObjectNode()),
            )

        assertThat(ResponseMapper.findProblems("done", rules))
            .containsExactlyInAnyOrder(
                "step 'done': 'ok' is not a status code or a class such as 4xx",
                "step 'done': status '200' is in more than one response rule",
            )
    }

    @Test
    fun `report values that cannot work, including inside nested objects`() {
        val map =
            mapper.readTree(
                """{"a": {"from": "cookie"}, "b": {"from": "body"}, "c": {"from": "body", "path": "$.x[?("},
                    "d": {"from": "header"}, "e": {"from": "template"}, "f": {"from": "status", "colour": "red"},
                    "g": {"from": "status", "optional": "yes"}, "nested": {"h": {"from": "body", "path": "$.x[?("}},
                    "ok": {"from": "body", "path": "$.items[?(@.on)].id"}}""",
            ) as ObjectNode

        val problems = ResponseMapper.findProblems("done", listOf(ResponseRule(listOf("200"), map)))

        assertThat(problems).hasSize(8).allMatch { it.startsWith("step 'done': response rule 1: ") }
        assertThat(problems.joinToString("\n"))
            .contains(
                "'cookie' is not one of",
                "'b': a body source needs a path",
                "'c': '$.x[?(' is not a valid JSONPath",
            ).contains("'d': a header source needs a name", "'e': a template source needs a value")
            .contains("'f' has an unknown key 'colour'", "'g': optional must be true or false", "'h': '$.x[?('")
    }
}
