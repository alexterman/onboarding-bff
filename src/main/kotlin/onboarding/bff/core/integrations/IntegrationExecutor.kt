package onboarding.bff.core.integrations

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.flow.Integration
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.integrations.rest.RestAnswer
import onboarding.bff.integrations.rest.RestCall
import onboarding.bff.integrations.rest.RestIntegrationClient
import org.eclipse.microprofile.config.Config
import java.time.Duration
import java.util.UUID

private val logger = KotlinLogging.logger {}
private val mapper = jacksonObjectMapper()

private const val ENVIRONMENT_PREFIX = "env."

data class IntegrationContext(
    val onboardingId: UUID,
    val flowType: String,
    val flowVersion: Int,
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

        val answer = callIntegration(step, integration, context)
        val payload = mapAnswer(step, integration, answer)
        val response = answer.takeIf { integration.dataContract.storeResponse }?.let { toResponseNode(it) }

        return IntegrationOutcome(step.copy(payload = payload), response)
    }

    fun findProblems(step: StepDefinition): List<String> {
        val integration = step.integration ?: return emptyList()
        val connectivity = integration.connectivity
        val request = integration.dataContract.request
        val names =
            buildList {
                addAll(PlaceholderResolver.names(connectivity.url))
                request.headers.values.flatMapTo(this) { PlaceholderResolver.names(it) }
                addAll(PlaceholderResolver.names(request.payload))
            }

        val responseProblems = ResponseMapper.findProblems(step.id, integration.dataContract.response)
        val typeProblems =
            listOf("step '${step.id}' uses integration type '${integration.type}', which is not supported yet")
                .filter { integration.type != "sync-rest" }

        return typeProblems + responseProblems +
            names
                .distinct()
                .filterNot {
                    isKnown(
                        it,
                    )
                }.map { $$"step '$${step.id}' uses unknown placeholder '${$$it}'" }
    }

    private fun callIntegration(
        step: StepDefinition,
        integration: Integration,
        context: IntegrationContext,
    ): RestAnswer {
        val values = context.values()
        val resolve = { name: String -> values[name] ?: environmentValue(name) }
        val connectivity = integration.connectivity
        val request = integration.dataContract.request
        val rules = integration.dataContract.response
        val headers =
            request.headers.mapValues { PlaceholderResolver.render(it.value, resolve) } +
                mapOf(
                    "Idempotency-Key" to "${context.onboardingId}:${step.id}",
                    "X-Onboarding-ID" to values.getValue("onboardingId"),
                )
        val call =
            RestCall(
                PlaceholderResolver.render(connectivity.url, resolve),
                connectivity.method,
                headers,
                PlaceholderResolver.render(request.payload, resolve),
                Duration.ofSeconds(connectivity.timeoutSeconds.toLong()),
                connectivity.retries,
            ) { ResponseMapper.findRule(rules, it) != null }

        return client.call(call)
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

    private fun isKnown(name: String): Boolean =
        name in IntegrationContext.NAMES ||
            (
                name.startsWith(ENVIRONMENT_PREFIX) &&
                    environment.getOptionalValue(name.removePrefix(ENVIRONMENT_PREFIX), String::class.java).isPresent
            )

    private fun environmentValue(name: String): String =
        environment.getValue(name.removePrefix(ENVIRONMENT_PREFIX), String::class.java)
}
