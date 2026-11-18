package onboarding.bff.flow

import io.github.oshai.kotlinlogging.KotlinLogging
import io.quarkus.runtime.StartupEvent
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.event.Observes

private val logger = KotlinLogging.logger {}

/** Holds the active flows loaded from the database at startup. An invalid flow stops the application; having none is allowed. */
@ApplicationScoped
class FlowRegistry(
    private val repository: FlowRepository,
) {
    private lateinit var flows: Map<String, FlowDefinition>

    fun onStart(
        @Observes event: StartupEvent,
    ) = reload()

    /** Re-reads the active flows from the database. */
    fun reload() {
        flows = FlowLoader().load(repository.findActiveDocuments())
        if (flows.isEmpty()) logger.warn { "No active flows in flow_definitions; no onboarding can be started" }
        else logger.info { "Loaded flows: ${flows.map { "${it.key} v${it.value.version}" }}" }
    }

    fun findByType(type: String): FlowDefinition? = flows[type]
}
