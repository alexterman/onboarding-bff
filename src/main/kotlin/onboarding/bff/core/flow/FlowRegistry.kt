package onboarding.bff.core.flow

import io.github.oshai.kotlinlogging.KotlinLogging
import io.quarkus.cache.CacheKey
import io.quarkus.cache.CacheResult
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.exceptions.UnknownFlowTypeException
import onboarding.bff.persistence.FlowRepository

private val logger = KotlinLogging.logger {}

@ApplicationScoped
class FlowRegistry(
    private val flowRepository: FlowRepository,
) {
    @CacheResult(cacheName = "flows")
    fun getFlow(
        @CacheKey flowType: String,
    ): Flow {
        val flowDocument = flowRepository.findFlowByType(flowType) ?: throw UnknownFlowTypeException(flowType)

        val flow = FlowParser().parseFlow(flowDocument)
        logger.debug { "Loaded flow [type: $flowType, version: ${flow.version}]" }
        return flow
    }
}
