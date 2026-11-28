package onboarding.bff.persistence

import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.flow.FlowDocument
import onboarding.bff.persistence.jooq.tables.references.FLOW_DEFINITIONS
import org.jooq.DSLContext
import org.jooq.impl.DSL

@ApplicationScoped
class FlowRepository(
    private val dsl: DSLContext,
) {
    fun findFlowByType(flowType: String): FlowDocument? =
        dsl
            .select(FLOW_DEFINITIONS.ID, FLOW_DEFINITIONS.DOCUMENT)
            .from(FLOW_DEFINITIONS)
            .where(
                FLOW_DEFINITIONS.ACTIVE.isTrue.and(
                    DSL.field("{0} ->> 'type'", String::class.java, FLOW_DEFINITIONS.DOCUMENT).eq(flowType),
                ),
            ).fetchOne {
                FlowDocument("flow_definitions#${it[FLOW_DEFINITIONS.ID]}", it[FLOW_DEFINITIONS.DOCUMENT]!!.data())
            }
}
