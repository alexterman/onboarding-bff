package onboarding.bff.core.integrations

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper

private val mapper = jacksonObjectMapper()

fun jsonExample(path: String): JsonNode = mapper.readTree(object {}.javaClass.getResource("/$path")!!.readText())
