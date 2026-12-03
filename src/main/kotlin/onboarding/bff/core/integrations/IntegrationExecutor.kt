package onboarding.bff.core.integrations

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.exceptions.IntegrationNotSupportedException
import onboarding.bff.core.flow.Integration
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.integrations.rest.RestCall
import onboarding.bff.integrations.rest.RestIntegrationClient
import org.eclipse.microprofile.config.Config
import java.time.Duration
import java.util.UUID

private val logger = KotlinLogging.logger {}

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

@ApplicationScoped
class IntegrationExecutor(
    private val client: RestIntegrationClient,
    private val environment: Config,
) {
    fun invoke(
        step: StepDefinition,
        context: IntegrationContext,
    ): StepDefinition {
        val integration = step.integration
        logger.debug { "invoke [stepId: ${step.id}, hasIntegration: ${integration != null}]" }

        return if (integration ==
            null
        ) {
            step
        } else {
            step.copy(payload = mergeResponseIntoPayload(step, integration, context))
        }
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

        return responseProblems +
            names
                .distinct()
                .filterNot {
                    isKnown(
                        it,
                    )
                }.map { $$"step '$${step.id}' uses unknown placeholder '${$$it}'" }
    }

    private fun mergeResponseIntoPayload(
        step: StepDefinition,
        integration: Integration,
        context: IntegrationContext,
    ): ObjectNode {
        if (integration.type != "sync-rest") throw IntegrationNotSupportedException(integration.type)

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

        val answer = client.call(call)
        val payload = step.payload?.deepCopy() ?: JsonNodeFactory.instance.objectNode()
        val rule = checkNotNull(ResponseMapper.findRule(rules, answer.status))
        payload.setAll<JsonNode>(ResponseMapper.pick(answer, rule))
        logger.debug { "invoke returns payload fields ${payload.fieldNames().asSequence().toList()}" }

        return payload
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
