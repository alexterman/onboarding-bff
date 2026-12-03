package onboarding.bff.core.flow

import io.github.oshai.kotlinlogging.KotlinLogging
import io.quarkus.cache.CacheKey
import io.quarkus.cache.CacheResult
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.challenges.ChallengeProviders
import onboarding.bff.core.exceptions.InvalidFlowException
import onboarding.bff.core.exceptions.UnknownFlowTypeException
import onboarding.bff.core.integrations.IntegrationExecutor
import onboarding.bff.persistence.FlowRepository

private val logger = KotlinLogging.logger {}

@ApplicationScoped
class FlowRegistry(
    private val flowRepository: FlowRepository,
    private val challengeProviders: ChallengeProviders,
    private val integrationExecutor: IntegrationExecutor,
    private val flowParser: FlowParser,
) {
    @CacheResult(cacheName = "newest-flows")
    fun getNewestFlow(
        @CacheKey flowType: String,
    ): Flow {
        logger.debug { "getNewestFlow [flowType: $flowType]" }
        val newestFirst = flowRepository.findByTypeNewestFirst(flowType)
        if (newestFirst.isEmpty()) throw UnknownFlowTypeException(flowType)

        val flow = parseNewestValid(newestFirst)
        logger.debug { "getNewestFlow returns [version: ${flow.version}, steps: ${flow.steps.map { it.id }}]" }
        return flow
    }

    @CacheResult(cacheName = "flows")
    fun getFlow(
        @CacheKey flowType: String,
        @CacheKey version: Int,
    ): Flow {
        logger.debug { "getFlow [flowType: $flowType, version: $version]" }
        val flowDocument =
            flowRepository.findByTypeAndVersion(flowType, version)
                ?: error("Flow '$flowType' version $version does not exist")

        val flow = parse(flowDocument)
        logger.debug { "getFlow returns [version: ${flow.version}, steps: ${flow.steps.map { it.id }}]" }
        return flow
    }

    private fun parseNewestValid(newestFirst: List<FlowDocument>): Flow {
        var newestFailure: InvalidFlowException? = null

        for (flowDocument in newestFirst) {
            try {
                return parse(flowDocument)
            } catch (e: InvalidFlowException) {
                logger.error(e) { "Skipping invalid ${flowDocument.name}" }
                newestFailure = newestFailure ?: e
            }
        }

        throw checkNotNull(newestFailure)
    }

    private fun parse(flowDocument: FlowDocument): Flow {
        val flow = flowParser.parseFlow(flowDocument)
        checkProvidersAreAvailable(flow, flowDocument)
        checkIntegrationsAreUsable(flow, flowDocument)
        logger.debug { "Loaded ${flowDocument.name} [type: ${flow.type}, version: ${flow.version}]" }
        return flow
    }

    private fun checkIntegrationsAreUsable(
        flow: Flow,
        flowDocument: FlowDocument,
    ) {
        val firstStepProblem =
            flow.entryStep.takeIf { it.integration != null }?.let {
                "step '${it.id}' is the first step, which cannot have an integration: no onboarding exists yet"
            }
        val problems =
            (listOfNotNull(firstStepProblem) + flow.steps.flatMap { integrationExecutor.findProblems(it) })
                .map { "${flowDocument.name}: $it" }
        if (problems.isNotEmpty()) throw InvalidFlowException(problems)
    }

    private fun checkProvidersAreAvailable(
        flow: Flow,
        flowDocument: FlowDocument,
    ) {
        val problems =
            flow.steps.flatMap { step ->
                step.challenge
                    ?.options
                    .orEmpty()
                    .filterNot { challengeProviders.isAvailable(it.provider) }
                    .map {
                        "${flowDocument.name}: step '${step.id}' uses unknown or unconfigured provider '${it.provider}'"
                    }
            }
        if (problems.isNotEmpty()) throw InvalidFlowException(problems)
    }
}
