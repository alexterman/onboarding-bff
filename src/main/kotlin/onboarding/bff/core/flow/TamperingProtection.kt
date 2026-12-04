package onboarding.bff.core.flow

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.NullNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import java.security.MessageDigest

private val mapper = jacksonObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)

data class TamperingProtection(
    val fields: List<String>,
) {
    fun signText(values: ObjectNode): String {
        val signed = JsonNodeFactory.instance.objectNode()
        fields.sorted().forEach { signed.set<JsonNode>(it, values.get(it) ?: NullNode.instance) }
        val canonical = mapper.writeValueAsString(mapper.convertValue(signed, Map::class.java))

        return MessageDigest
            .getInstance(
                "SHA-256",
            ).digest(canonical.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
