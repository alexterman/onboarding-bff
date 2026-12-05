package onboarding.bff.core.flow

import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.treeToValue
import onboarding.bff.core.integrations.jsonExample
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class TamperingProtectionShould {
    private val mapper = jacksonObjectMapper()

    @ParameterizedTest
    @ValueSource(
        strings = [
            "same-values",
            "other-key-order",
            "unrelated-field-differs",
            "text-differs",
            "version-differs",
            "field-missing",
            "nested-key-order",
            "number-written-with-a-decimal-point",
            "numbers-inside-an-object-and-an-array",
            "different-numbers",
        ],
    )
    fun `give one signature for the same protected values and another when they change`(case: String) {
        // Given
        val example = jsonExample("tampering/$case.json")
        val protection: TamperingProtection = mapper.treeToValue(example.get("config"))

        // When
        val sentSignature = protection.signText(example.get("values") as ObjectNode)
        val receivedSignature = protection.signText(example.get("other") as ObjectNode)

        // Then
        assertThat(sentSignature == receivedSignature).isEqualTo(example.get("same").asBoolean())
    }
}
