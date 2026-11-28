package onboarding.bff.persistence

import com.fasterxml.jackson.databind.node.ObjectNode
import jakarta.enterprise.context.ApplicationScoped
import jakarta.transaction.Transactional
import onboarding.bff.persistence.jooq.tables.references.ONBOARDINGS
import onboarding.bff.persistence.jooq.tables.references.STEP_SUBMISSIONS
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.impl.DSL
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

data class Onboarding(
    val onboardingId: UUID,
    val flowType: String,
    val flowVersion: Int,
    val expiresAt: Instant,
)

@ApplicationScoped
class OnboardingRepository(
    private val dsl: DSLContext,
) {
    fun create(
        flowType: String,
        flowVersion: Int,
        expiresAt: Instant,
    ): UUID {
        val onboardingId = UUID.randomUUID()
        dsl
            .insertInto(ONBOARDINGS)
            .set(ONBOARDINGS.ID, onboardingId)
            .set(ONBOARDINGS.FLOW_TYPE, flowType)
            .set(ONBOARDINGS.FLOW_VERSION, flowVersion)
            .set(ONBOARDINGS.EXPIRES_AT, expiresAt.atOffset(ZoneOffset.UTC))
            .execute()
        return onboardingId
    }

    fun findById(onboardingId: UUID): Onboarding? =
        dsl
            .select(ONBOARDINGS.FLOW_TYPE, ONBOARDINGS.FLOW_VERSION, ONBOARDINGS.EXPIRES_AT)
            .from(ONBOARDINGS)
            .where(ONBOARDINGS.ID.eq(onboardingId))
            .fetchOne {
                Onboarding(
                    onboardingId,
                    it[ONBOARDINGS.FLOW_TYPE]!!,
                    it[ONBOARDINGS.FLOW_VERSION]!!,
                    it[ONBOARDINGS.EXPIRES_AT]!!.toInstant(),
                )
            }

    @Transactional
    fun saveCompletedStep(
        onboardingId: UUID,
        stepId: String,
        input: ObjectNode,
        completesOnboarding: Boolean,
    ) {
        val nextSubmissionVersion =
            DSL.coalesce(DSL.max(STEP_SUBMISSIONS.SUBMISSION_VERSION), 0).plus(1)
        dsl
            .insertInto(
                STEP_SUBMISSIONS,
                STEP_SUBMISSIONS.ONBOARDING_ID,
                STEP_SUBMISSIONS.STEP_ID,
                STEP_SUBMISSIONS.SUBMISSION_VERSION,
                STEP_SUBMISSIONS.INPUT,
                STEP_SUBMISSIONS.STATUS,
            ).select(
                dsl
                    .select(
                        DSL.inline(onboardingId),
                        DSL.inline(stepId),
                        nextSubmissionVersion,
                        DSL.inline(JSONB.valueOf(input.toString())),
                        DSL.inline("COMPLETED"),
                    ).from(STEP_SUBMISSIONS)
                    .where(STEP_SUBMISSIONS.ONBOARDING_ID.eq(onboardingId).and(STEP_SUBMISSIONS.STEP_ID.eq(stepId))),
            ).execute()
        if (completesOnboarding) markCompleted(onboardingId)
    }

    private fun markCompleted(onboardingId: UUID) {
        dsl
            .update(ONBOARDINGS)
            .set(ONBOARDINGS.STATUS, "COMPLETED")
            .where(ONBOARDINGS.ID.eq(onboardingId))
            .execute()
    }

    fun completedStepHistory(onboardingId: UUID): List<String> =
        dsl
            .select(STEP_SUBMISSIONS.STEP_ID)
            .from(STEP_SUBMISSIONS)
            .where(STEP_SUBMISSIONS.ONBOARDING_ID.eq(onboardingId).and(STEP_SUBMISSIONS.STATUS.eq("COMPLETED")))
            .orderBy(STEP_SUBMISSIONS.ID)
            .fetch { it[STEP_SUBMISSIONS.STEP_ID]!! }
}
