package onboarding.bff.flow

import io.github.oshai.kotlinlogging.KotlinLogging
import io.quarkus.cache.CacheKey
import io.quarkus.cache.CacheResult
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.exceptions.UnknownFlowTypeException

private val logger = KotlinLogging.logger {}

@ApplicationScoped
class FlowRegistry(
    private val flowRepository: FlowRepository,
) {
    @CacheResult(cacheName = "flows")
    fun getByType(
        @CacheKey type: String,
    ): Flow {
        val flowDocument = flowRepository.findFlowByType(type) ?: throw UnknownFlowTypeException(type)

        val flow = FlowParser().parseFlow(flowDocument)
        logger.debug { "Loaded flow [type: $type, version: ${flow.version}]" }
        return flow
    }
}
