package onboarding.bff.core.flow

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.NullNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import java.security.MessageDigest

private const val STORED_KEY = "tamperingProtection"

private val mapper = jacksonObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)

data class TamperingProtection(
    val target: String,
    val store: String,
) {
    fun signText(values: ObjectNode): String {
        val bound = JsonNodeFactory.instance.objectNode()
        bound.set<JsonNode>("store", values.get(store) ?: NullNode.instance)
        bound.set<JsonNode>("target", values.get(target) ?: NullNode.instance)
        val canonical = mapper.writeValueAsString(mapper.convertValue(bound, Map::class.java))

        return MessageDigest
            .getInstance(
                "SHA-256",
            ).digest(canonical.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    fun buildValueToStore(input: ObjectNode): ObjectNode {
        val result = JsonNodeFactory.instance.objectNode()
        result.putObject(STORED_KEY).set<JsonNode>(store, input.get(store) ?: NullNode.instance)

        return result
    }
}
