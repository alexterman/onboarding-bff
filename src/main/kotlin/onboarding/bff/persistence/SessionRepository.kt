package onboarding.bff.persistence

import com.fasterxml.jackson.databind.node.ObjectNode
import jakarta.enterprise.context.ApplicationScoped
import jakarta.transaction.Transactional
import onboarding.bff.persistence.jooq.tables.references.ONBOARDING_SESSIONS
import onboarding.bff.persistence.jooq.tables.references.STEP_SUBMISSIONS
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.impl.DSL
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

data class OnboardingSession(
    val onboardingId: UUID,
    val flowType: String,
    val expiresAt: Instant,
)

@ApplicationScoped
class SessionRepository(
    private val dsl: DSLContext,
) {
    fun startSession(
        flowType: String,
        expiresAt: Instant,
    ): UUID {
        val onboardingId = UUID.randomUUID()
        dsl
            .insertInto(ONBOARDING_SESSIONS)
            .set(ONBOARDING_SESSIONS.ID, onboardingId)
            .set(ONBOARDING_SESSIONS.FLOW_TYPE, flowType)
            .set(ONBOARDING_SESSIONS.EXPIRES_AT, expiresAt.atOffset(ZoneOffset.UTC))
            .execute()
        return onboardingId
    }

    fun findUnexpiredSession(onboardingId: UUID): OnboardingSession? =
        dsl
            .select(ONBOARDING_SESSIONS.FLOW_TYPE, ONBOARDING_SESSIONS.EXPIRES_AT)
            .from(ONBOARDING_SESSIONS)
            .where(
                ONBOARDING_SESSIONS.ID
                    .eq(
                        onboardingId,
                    ).and(ONBOARDING_SESSIONS.EXPIRES_AT.gt(DSL.currentOffsetDateTime())),
            ).fetchOne {
                OnboardingSession(
                    onboardingId,
                    it[ONBOARDING_SESSIONS.FLOW_TYPE]!!,
                    it[ONBOARDING_SESSIONS.EXPIRES_AT]!!.toInstant(),
                )
            }

    @Transactional
    fun recordCompletedSubmission(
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
        if (completesOnboarding) markSessionCompleted(onboardingId)
    }

    private fun markSessionCompleted(onboardingId: UUID) {
        dsl
            .update(ONBOARDING_SESSIONS)
            .set(ONBOARDING_SESSIONS.STATUS, "COMPLETED")
            .where(ONBOARDING_SESSIONS.ID.eq(onboardingId))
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
