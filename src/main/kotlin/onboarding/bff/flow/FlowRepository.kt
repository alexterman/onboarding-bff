package onboarding.bff.flow

import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.persistence.jooq.tables.references.FLOW_DEFINITIONS
import org.jooq.DSLContext

@ApplicationScoped
class FlowRepository(
    private val dsl: DSLContext,
) {
    fun findActiveFlowDocuments(): Map<String, String> =
        dsl
            .select(FLOW_DEFINITIONS.ID, FLOW_DEFINITIONS.DOCUMENT)
            .from(FLOW_DEFINITIONS)
            .where(FLOW_DEFINITIONS.ACTIVE.isTrue)
            .orderBy(FLOW_DEFINITIONS.ID)
            .fetch()
            .associate { "flow_definitions#${it[FLOW_DEFINITIONS.ID]}" to it[FLOW_DEFINITIONS.DOCUMENT]!!.data() }
}
