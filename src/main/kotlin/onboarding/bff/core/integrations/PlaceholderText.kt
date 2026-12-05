package onboarding.bff.core.integrations

import com.fasterxml.jackson.databind.JsonNode

fun JsonNode.toPlaceholderText(): String? =
    when {
        isNull || isMissingNode -> null
        isValueNode -> asText()
        else -> toString()
    }
