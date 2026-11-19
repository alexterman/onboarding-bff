package onboarding.bff.flow

import io.github.oshai.kotlinlogging.KotlinLogging
import io.quarkus.runtime.StartupEvent
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.event.Observes

private val logger = KotlinLogging.logger {}

@ApplicationScoped
class FlowRegistry(
    private val flowRepository: FlowRepository,
) {
    private lateinit var flows: Map<String, FlowDefinition>

    fun onStart(
        @Observes event: StartupEvent,
    ) = reload()

    fun reload() {
        flows = FlowLoader().loadFlows(flowRepository.findActiveFlowDocuments())
        if (flows.isEmpty()) logger.warn { "No active flows in flow_definitions; no onboarding can be started" }
        else logger.info { "Loaded flows: ${flows.map { "${it.key} v${it.value.version}" }}" }
    }

    fun findByType(type: String): FlowDefinition? = flows[type]
}
