package onboarding.bff.core.integrations

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.exceptions.PermanentIntegrationFailureException
import onboarding.bff.core.flow.ChallengeOption
import onboarding.bff.core.flow.CompletedStep
import onboarding.bff.core.flow.Flow
import onboarding.bff.core.flow.Integration
import onboarding.bff.core.flow.ResponseRule
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.integrations.rest.RestAnswer
import onboarding.bff.integrations.rest.RestCall
import onboarding.bff.integrations.rest.RestIntegrationClient
import org.eclipse.microprofile.config.Config
import java.net.URLEncoder
import java.time.Duration
import java.util.UUID

private val logger = KotlinLogging.logger {}
private val mapper = jacksonObjectMapper()

private const val ENVIRONMENT_PREFIX = "env."

private val DATA_PREFIXES = listOf("input.", "proof.", "stored.")

const val REST_PROVIDER = "REST"
private const val STORED_PREFIX = "stored."

data class IntegrationContext(
    val onboardingId: UUID,
    val flowType: String,
    val flowVersion: Int,
    val storedSteps: List<CompletedStep> = emptyList(),
) {
    fun values(): Map<String, String> =
        mapOf(
            "onboardingId" to onboardingId.toString(),
            "flowType" to flowType,
            "flowVersion" to flowVersion.toString(),
        )

    companion object {
        val NAMES = setOf("onboardingId", "flowType", "flowVersion")
    }
}

data class MatchedAnswer(
    val answer: RestAnswer,
    val rule: ResponseRule,
)

data class IntegrationOutcome(
    val step: StepDefinition,
    val response: ObjectNode?,
)

@ApplicationScoped
class IntegrationExecutor(
    private val client: RestIntegrationClient,
    private val environment: Config,
) {
    fun invoke(
        step: StepDefinition,
        context: IntegrationContext,
    ): StepDefinition = run(step, context).step

    fun run(
        step: StepDefinition,
        context: IntegrationContext,
    ): IntegrationOutcome {
        val integration = step.integration
        logger.debug { "run [stepId: ${step.id}, hasIntegration: ${integration != null}]" }
        if (integration == null) return IntegrationOutcome(step, null)

        val answer = call(integration, context, "${context.onboardingId}:${step.id}") { null }
        val payload = mapAnswer(step, integration, answer)
        val response = answer.takeIf { integration.dataContract.storeResponse }?.let { toResponseNode(it) }

        return IntegrationOutcome(step.copy(payload = payload), response)
    }

    fun findProblems(
        flow: Flow,
        step: StepDefinition,
    ): List<String> {
        val label = "step '${step.id}'"
        val stepProblems =
            step.integration?.let {
                findProblems(label, it, isExtraNameKnown = { name -> isStoredNameKnown(flow, step, name) }) +
                    findOutcomeProblems(label, it, false)
            }
        val challengeProblems =
            step.challenge
                ?.options
                .orEmpty()
                .flatMap { option -> findChallengeProblems(step, option) }

        return stepProblems.orEmpty() + challengeProblems
    }

    fun callMatching(
        integration: Integration,
        context: IntegrationContext,
        idempotencyKey: String,
        findExtraValue: (String) -> String?,
    ): MatchedAnswer {
        val answer = call(integration, context, idempotencyKey, findExtraValue)
        val rule = checkNotNull(ResponseMapper.findRule(integration.dataContract.response, answer.status))

        return MatchedAnswer(answer, rule)
    }

    private fun findChallengeProblems(
        step: StepDefinition,
        option: ChallengeOption,
    ): List<String> {
        val label = "step '${step.id}' challenge option '${option.type}'"
        val schemaFields =
            step.schema
                ?.path("properties")
                ?.fieldNames()
                ?.asSequence()
                ?.toSet()
                .orEmpty() -
                step.storeConfig
                    ?.ignoredFields
                    .orEmpty()
                    .toSet()
        val isRest = option.provider == REST_PROVIDER
        val missing =
            listOf("initiate" to option.initiate, "confirm" to option.confirm)
                .filter { (_, call) -> isRest && call == null }
                .map { (name, _) -> "$label uses provider $REST_PROVIDER and needs $name" }
        val unexpected =
            listOf("initiate" to option.initiate, "confirm" to option.confirm)
                .filter { (_, call) -> !isRest && call != null }
                .map { (name, _) -> "$label has $name but its provider is not $REST_PROVIDER" }
        val calls =
            listOfNotNull(
                option.initiate?.let { Triple("initiate", it, false) },
                option.confirm?.let { Triple("confirm", it, true) },
            ).flatMap { (name, call, isConfirm) ->
                val callLabel = "$label $name"
                val storeResponseProblem =
                    "$callLabel: storeResponse is not supported in a challenge call".takeIf {
                        call.dataContract.storeResponse
                    }
                val known = { placeholder: String ->
                    placeholder == "challengeId" ||
                        (placeholder.startsWith("input.") && placeholder.removePrefix("input.") in schemaFields) ||
                        (isConfirm && placeholder.startsWith("proof."))
                }

                findProblems(callLabel, call, known) + findOutcomeProblems(callLabel, call, isConfirm) +
                    listOfNotNull(storeResponseProblem)
            }

        return missing + unexpected + calls
    }

    private fun findOutcomeProblems(
        label: String,
        integration: Integration,
        isOutcomeRequired: Boolean,
    ): List<String> =
        integration.dataContract.response.mapIndexedNotNull { index, rule ->
            when {
                isOutcomeRequired && rule.outcome == null -> {
                    "$label: response rule ${index + 1} needs an outcome"
                }

                !isOutcomeRequired && rule.outcome != null -> {
                    "$label: response rule ${index + 1} must not have an outcome"
                }

                else -> {
                    null
                }
            }
        }

    private fun findProblems(
        label: String,
        integration: Integration,
        isExtraNameKnown: (String) -> Boolean,
    ): List<String> {
        val connectivity = integration.connectivity
        val request = integration.dataContract.request
        val names =
            buildList {
                addAll(PlaceholderResolver.names(connectivity.url))
                request.headers.values.flatMapTo(this) { PlaceholderResolver.names(it) }
                addAll(PlaceholderResolver.names(request.payload))
            }

        val responseProblems = ResponseMapper.findProblems(label, integration.dataContract.response)
        val typeProblems =
            listOf("$label uses integration type '${integration.type}', which is not supported yet")
                .filter { integration.type != "sync-rest" }

        return typeProblems + responseProblems +
            names
                .distinct()
                .filterNot { isKnown(it) || isExtraNameKnown(it) }
                .map { $$"$$label uses unknown placeholder '${$$it}'" }
    }

    fun call(
        integration: Integration,
        context: IntegrationContext,
        idempotencyKey: String,
        findExtraValue: (String) -> String?,
    ): RestAnswer {
        val values = context.values()
        val resolve = { name: String ->
            findExtraValue(name) ?: values[name] ?: findStoredValue(context, name) ?: environmentValue(name)
        }
        val connectivity = integration.connectivity
        val request = integration.dataContract.request
        val rules = integration.dataContract.response
        val headers =
            request.headers.mapValues { PlaceholderResolver.render(it.value, resolve) } +
                mapOf(
                    "Idempotency-Key" to idempotencyKey,
                    "X-Onboarding-ID" to values.getValue("onboardingId"),
                )
        val restCall =
            RestCall(
                PlaceholderResolver.render(connectivity.url) { encodeDataValueForUrl(it, resolve(it)) },
                connectivity.method,
                headers,
                PlaceholderResolver.render(request.payload, resolve),
                Duration.ofSeconds(connectivity.timeoutSeconds.toLong()),
                connectivity.retries,
            ) { ResponseMapper.findRule(rules, it) != null }

        return client.call(restCall)
    }

    private fun mapAnswer(
        step: StepDefinition,
        integration: Integration,
        answer: RestAnswer,
    ): ObjectNode {
        val payload = step.payload?.deepCopy() ?: JsonNodeFactory.instance.objectNode()
        val rule = checkNotNull(ResponseMapper.findRule(integration.dataContract.response, answer.status))
        payload.setAll<JsonNode>(ResponseMapper.pick(answer, rule))
        logger.debug { "run returns payload fields ${payload.fieldNames().asSequence().toList()}" }

        return payload
    }

    private fun toResponseNode(answer: RestAnswer): ObjectNode {
        val response = JsonNodeFactory.instance.objectNode().put("status", answer.status)
        val headers = response.putObject("headers")
        answer.headers.forEach { (name, value) -> headers.put(name, value) }
        response.set<JsonNode>("body", parseBody(answer.body))

        return response
    }

    private fun parseBody(body: String): JsonNode =
        try {
            mapper.readTree(body) ?: TextNode(body)
        } catch (e: JsonProcessingException) {
            TextNode(body)
        }

    private fun encodeDataValueForUrl(
        name: String,
        value: String,
    ): String =
        if (DATA_PREFIXES.any {
                name.startsWith(
                    it,
                )
            }
        ) {
            URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")
        } else {
            value
        }

    private fun isStoredNameKnown(
        flow: Flow,
        step: StepDefinition,
        name: String,
    ): Boolean {
        val parts = name.split(".")
        if (parts.size < 4 || parts[0] != "stored" || step.id == flow.entryStep.id) return false

        val source = flow.steps.firstOrNull { it.id == parts[1] && it.id != step.id } ?: return false
        val savedFields =
            source.schema
                ?.path("properties")
                ?.fieldNames()
                ?.asSequence()
                ?.toSet()
                .orEmpty() -
                source.storeConfig
                    ?.ignoredFields
                    .orEmpty()
                    .toSet()

        return when (parts[2]) {
            "input" -> parts[3] in savedFields
            "result" -> true
            else -> false
        }
    }

    private fun findStoredValue(
        context: IntegrationContext,
        name: String,
    ): String? {
        if (!name.startsWith(STORED_PREFIX)) return null

        val parts = name.removePrefix(STORED_PREFIX).split(".")
        val saved = context.storedSteps.firstOrNull { it.stepId == parts[0] }
        val root =
            when (parts.getOrNull(1)) {
                "input" -> saved?.input
                "result" -> saved?.result
                else -> null
            }
        val value = parts.drop(2).fold<String, JsonNode?>(root) { node, field -> node?.get(field) }

        return value?.toPlaceholderText()
            ?: throw PermanentIntegrationFailureException("there is no saved value for '$name'")
    }

    private fun isKnown(name: String): Boolean =
        name in IntegrationContext.NAMES ||
            (
                name.startsWith(ENVIRONMENT_PREFIX) &&
                    environment.getOptionalValue(name.removePrefix(ENVIRONMENT_PREFIX), String::class.java).isPresent
            )

    private fun environmentValue(name: String): String =
        environment.getValue(name.removePrefix(ENVIRONMENT_PREFIX), String::class.java)
}
