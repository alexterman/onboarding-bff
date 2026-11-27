package onboarding.bff.flow

import io.github.oshai.kotlinlogging.KotlinLogging
import io.quarkus.cache.CacheKey
import io.quarkus.cache.CacheResult
import jakarta.enterprise.context.ApplicationScoped

private val logger = KotlinLogging.logger {}

@ApplicationScoped
class FlowRegistry(
    private val flowRepository: FlowRepository,
) {
    @CacheResult(cacheName = "flows")
    fun getByType(
        @CacheKey type: String,
    ): FlowDefinition {
        val flowDocuments = flowRepository.findActiveFlowDocument(type)
        if (flowDocuments.isEmpty()) throw UnknownFlowTypeException(type)

        val flow = FlowLoader().loadFlows(flowDocuments).getValue(type)
        logger.debug { "Loaded flow [type: $type, version: ${flow.version}]" }
        return flow
    }
}
