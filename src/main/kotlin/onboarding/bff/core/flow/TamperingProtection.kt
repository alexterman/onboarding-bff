package onboarding.bff.core.flow

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import java.math.BigDecimal
import java.security.MessageDigest

private val mapper = jacksonObjectMapper()

data class TamperingProtection(
    val fields: List<String>,
) {
    fun signText(values: ObjectNode): String {
        val canonical =
            fields.sorted().joinToString(",", "{", "}") { field ->
                mapper.writeValueAsString(field) + ":" + toCanonicalText(values.get(field))
            }

        return MessageDigest
            .getInstance(
                "SHA-256",
            ).digest(canonical.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun toCanonicalText(node: JsonNode?): String =
        when {
            node == null || node.isNull -> {
                "null"
            }

            node.isNumber -> {
                toCanonicalNumber(node.decimalValue())
            }

            node.isObject -> {
                node.fieldNames().asSequence().sorted().joinToString(",", "{", "}") {
                    mapper.writeValueAsString(it) + ":" + toCanonicalText(node.get(it))
                }
            }

            node.isArray -> {
                node.joinToString(",", "[", "]") { toCanonicalText(it) }
            }

            else -> {
                mapper.writeValueAsString(node)
            }
        }

    private fun toCanonicalNumber(number: BigDecimal): String =
        if (number.signum() == 0) "0" else number.stripTrailingZeros().toPlainString()
}
