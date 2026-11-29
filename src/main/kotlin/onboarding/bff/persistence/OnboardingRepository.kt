package onboarding.bff.persistence

import com.fasterxml.jackson.databind.node.ObjectNode
import io.github.oshai.kotlinlogging.KotlinLogging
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

private val logger = KotlinLogging.logger {}

enum class OnboardingStatus {
    IN_PROGRESS,
    COMPLETED,
    REJECTED,
}

enum class SubmissionStatus(
    val completesStep: Boolean,
) {
    COMPLETED(true),
    PASSED_THROUGH(true),
    FAILED(false),
    ERROR(false),
}

data class StepSubmission(
    val stepId: String,
    val status: SubmissionStatus,
    val input: ObjectNode,
    val result: ObjectNode? = null,
)

data class Onboarding(
    val onboardingId: UUID,
    val flowType: String,
    val flowVersion: Int,
    val expiresAt: Instant,
    val status: OnboardingStatus,
)

@ApplicationScoped
class OnboardingRepository(
    private val dsl: DSLContext,
) {
    @Transactional
    fun create(
        onboardingId: UUID,
        flowType: String,
        flowVersion: Int,
        expiresAt: Instant,
        startSubmission: StepSubmission,
        onboardingStatus: OnboardingStatus,
    ) {
        logger.debug {
            "create [onboardingId: $onboardingId, flowType: $flowType, version: $flowVersion, expiresAt: $expiresAt]"
        }
        dsl
            .insertInto(ONBOARDINGS)
            .set(ONBOARDINGS.ID, onboardingId)
            .set(ONBOARDINGS.FLOW_TYPE, flowType)
            .set(ONBOARDINGS.FLOW_VERSION, flowVersion)
            .set(ONBOARDINGS.EXPIRES_AT, expiresAt.atOffset(ZoneOffset.UTC))
            .execute()
        saveCompletedStep(onboardingId, startSubmission, onboardingStatus)
        logger.debug { "create done" }
    }

    fun findById(onboardingId: UUID): Onboarding? {
        logger.debug { "findById [onboardingId: $onboardingId]" }
        val onboarding =
            dsl
                .select(ONBOARDINGS.FLOW_TYPE, ONBOARDINGS.FLOW_VERSION, ONBOARDINGS.EXPIRES_AT, ONBOARDINGS.STATUS)
                .from(ONBOARDINGS)
                .where(ONBOARDINGS.ID.eq(onboardingId))
                .fetchOne {
                    Onboarding(
                        onboardingId,
                        it[ONBOARDINGS.FLOW_TYPE]!!,
                        it[ONBOARDINGS.FLOW_VERSION]!!,
                        it[ONBOARDINGS.EXPIRES_AT]!!.toInstant(),
                        OnboardingStatus.valueOf(it[ONBOARDINGS.STATUS]!!),
                    )
                }
        logger.debug { "findById returns $onboarding" }

        return onboarding
    }

    @Transactional
    fun saveCompletedStep(
        onboardingId: UUID,
        submission: StepSubmission,
        onboardingStatus: OnboardingStatus,
    ) {
        logger.debug {
            "saveCompletedStep [onboardingId: $onboardingId, stepId: ${submission.stepId}, " +
                "status: ${submission.status}, onboardingStatus: $onboardingStatus]"
        }
        saveSubmission(onboardingId, submission)
        updateStatus(onboardingId, onboardingStatus)
        logger.debug { "saveCompletedStep done" }
    }

    private fun saveSubmission(
        onboardingId: UUID,
        submission: StepSubmission,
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
                STEP_SUBMISSIONS.RESULT,
            ).select(
                dsl
                    .select(
                        DSL.inline(onboardingId),
                        DSL.inline(submission.stepId),
                        nextSubmissionVersion,
                        DSL.inline(toJsonb(submission.input)),
                        DSL.inline(submission.status.name),
                        DSL.inline(submission.result?.let { toJsonb(it) }, STEP_SUBMISSIONS.RESULT),
                    ).from(STEP_SUBMISSIONS)
                    .where(
                        STEP_SUBMISSIONS.ONBOARDING_ID
                            .eq(onboardingId)
                            .and(STEP_SUBMISSIONS.STEP_ID.eq(submission.stepId)),
                    ),
            ).execute()
    }

    private fun updateStatus(
        onboardingId: UUID,
        status: OnboardingStatus,
    ) {
        dsl
            .update(ONBOARDINGS)
            .set(ONBOARDINGS.STATUS, status.name)
            .where(ONBOARDINGS.ID.eq(onboardingId))
            .execute()
    }

    fun completedStepHistory(onboardingId: UUID): List<String> {
        logger.debug { "completedStepHistory [onboardingId: $onboardingId]" }
        val stepIds =
            dsl
                .select(STEP_SUBMISSIONS.STEP_ID)
                .from(STEP_SUBMISSIONS)
                .where(
                    STEP_SUBMISSIONS.ONBOARDING_ID
                        .eq(onboardingId)
                        .and(STEP_SUBMISSIONS.STATUS.`in`(completingStatuses())),
                ).orderBy(STEP_SUBMISSIONS.ID)
                .fetch { it[STEP_SUBMISSIONS.STEP_ID]!! }
        logger.debug { "completedStepHistory returns $stepIds" }

        return stepIds
    }

    private fun completingStatuses(): List<String> =
        SubmissionStatus.entries.filter { it.completesStep }.map { it.name }

    private fun toJsonb(json: ObjectNode): JSONB = JSONB.valueOf(json.toString())
}
