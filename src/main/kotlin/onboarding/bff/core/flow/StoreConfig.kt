package onboarding.bff.core.flow

import com.fasterxml.jackson.databind.node.ObjectNode

data class StoreConfig(
    val ignoredFields: List<String> = emptyList(),
) {
    fun removeIgnoredFields(input: ObjectNode): ObjectNode = input.deepCopy().apply { remove(ignoredFields) }
}
