package onboarding.bff.core.flow

import io.github.oshai.kotlinlogging.KotlinLogging
import io.quarkus.cache.CacheKey
import io.quarkus.cache.CacheResult
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.challenges.ChallengeProviders
import onboarding.bff.core.exceptions.InvalidFlowException
import onboarding.bff.core.exceptions.UnknownFlowTypeException
import onboarding.bff.persistence.FlowRepository

private val logger = KotlinLogging.logger {}

@ApplicationScoped
class FlowRegistry(
    private val flowRepository: FlowRepository,
    private val challengeProviders: ChallengeProviders,
) {
    @CacheResult(cacheName = "newest-flows")
    fun getNewestFlow(
        @CacheKey flowType: String,
    ): Flow {
        val newestFirst = flowRepository.findByTypeNewestFirst(flowType)
        if (newestFirst.isEmpty()) throw UnknownFlowTypeException(flowType)

        return parseNewestValid(newestFirst)
    }

    @CacheResult(cacheName = "flows")
    fun getFlow(
        @CacheKey flowType: String,
        @CacheKey version: Int,
    ): Flow {
        val flowDocument =
            flowRepository.findByTypeAndVersion(flowType, version)
                ?: error("Flow '$flowType' version $version does not exist")

        return parse(flowDocument)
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
        val flow = FlowParser().parseFlow(flowDocument)
        checkProvidersAreAvailable(flow, flowDocument)
        logger.debug { "Loaded ${flowDocument.name} [type: ${flow.type}, version: ${flow.version}]" }
        return flow
    }

    private fun checkProvidersAreAvailable(
        flow: Flow,
        flowDocument: FlowDocument,
    ) {
        val problems =
            flow.steps
                .filter { it.type == CHALLENGE && !challengeProviders.isAvailable(checkNotNull(it.provider)) }
                .map { "${flowDocument.name}: step '${it.id}' uses unknown or unconfigured provider '${it.provider}'" }
        if (problems.isNotEmpty()) throw InvalidFlowException(problems)
    }
}
