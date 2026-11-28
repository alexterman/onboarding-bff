package onboarding.bff.persistence

import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.flow.FlowDocument
import onboarding.bff.persistence.jooq.tables.references.FLOW_DEFINITIONS
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.JSONB
import org.jooq.Record2
import org.jooq.impl.DSL

@ApplicationScoped
class FlowRepository(
    private val dsl: DSLContext,
) {
    fun findByTypeNewestFirst(flowType: String): List<FlowDocument> =
        selectFlowDocuments()
            .where(documentField("type").eq(flowType))
            .orderBy(
                DSL
                    .field(
                        "{0} -> 'version'",
                        FLOW_DEFINITIONS.DOCUMENT.dataType,
                        FLOW_DEFINITIONS.DOCUMENT,
                    ).desc()
                    .nullsLast(),
            ).fetch { toFlowDocument(it) }

    fun findByTypeAndVersion(
        flowType: String,
        version: Int,
    ): FlowDocument? =
        selectFlowDocuments()
            .where(documentField("type").eq(flowType).and(documentField("version").eq(version.toString())))
            .fetchOne { toFlowDocument(it) }

    private fun selectFlowDocuments() =
        dsl
            .select(FLOW_DEFINITIONS.ID, FLOW_DEFINITIONS.DOCUMENT)
            .from(FLOW_DEFINITIONS)

    private fun toFlowDocument(row: Record2<Long?, JSONB?>) =
        FlowDocument("flow_definitions#${row[FLOW_DEFINITIONS.ID]}", row[FLOW_DEFINITIONS.DOCUMENT]!!.data())

    private fun documentField(name: String): Field<String> =
        DSL.field("{0} ->> {1}", String::class.java, FLOW_DEFINITIONS.DOCUMENT, DSL.inline(name))
}
