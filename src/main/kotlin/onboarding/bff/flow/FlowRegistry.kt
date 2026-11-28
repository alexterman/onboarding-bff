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
        val (documentName, flowJson) =
            flowRepository.findActiveFlowDocument(type).entries.singleOrNull() ?: throw UnknownFlowTypeException(type)

        val flow = FlowLoader().parseFlow(documentName, flowJson)
        logger.debug { "Loaded flow [type: $type, version: ${flow.version}]" }
        return flow
    }
}
