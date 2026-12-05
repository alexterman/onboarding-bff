package onboarding.bff.core.flow

import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import java.security.MessageDigest

private val mapper = jacksonObjectMapper()

data class TamperingProtection(
    val fields: List<String>,
) {
    fun signText(values: ObjectNode): String {
        val texts = fields.sorted().map { listOf(it, toText(values, it)) }
        val canonical = mapper.writeValueAsString(texts)

        return MessageDigest
            .getInstance(
                "SHA-256",
            ).digest(canonical.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun toText(
        values: ObjectNode,
        field: String,
    ): String =
        values.get(field)?.takeIf { it.isTextual }?.asText()
            ?: throw IllegalArgumentException("Protected field '$field' must be a string")
}
