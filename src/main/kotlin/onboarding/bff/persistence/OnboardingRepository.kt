package onboarding.bff.persistence

import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.enterprise.context.ApplicationScoped
import jakarta.transaction.Transactional
import onboarding.bff.core.exceptions.OnboardingEndedException
import onboarding.bff.core.flow.CompletedStep
import onboarding.bff.core.onboarding.OnboardingStatus
import onboarding.bff.persistence.jooq.tables.references.ONBOARDINGS
import onboarding.bff.persistence.jooq.tables.references.STEP_SUBMISSIONS
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.impl.DSL
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

private val logger = KotlinLogging.logger {}

enum class SubmissionStatus(
    val completesStep: Boolean,
) {
    PENDING(false),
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
    val challengeId: UUID? = null,
    val response: ObjectNode? = null,
) {
    fun pending(challengeId: UUID): StepSubmission = copy(status = SubmissionStatus.PENDING, challengeId = challengeId)

    fun copyWithInput(input: ObjectNode): StepSubmission = copy(input = input)

    fun toCompletedStep(): CompletedStep = CompletedStep(stepId, input, result, response)

    companion object {
        fun completed(
            stepId: String,
            input: ObjectNode,
            result: ObjectNode? = null,
            challengeId: UUID? = null,
            response: ObjectNode? = null,
        ): StepSubmission = StepSubmission(stepId, SubmissionStatus.COMPLETED, input, result, challengeId, response)
    }
}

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
        updateStatus(onboardingId, onboardingStatus)
        saveSubmission(onboardingId, submission)
        logger.debug { "saveCompletedStep done" }
    }

    @Transactional
    fun savePendingStep(
        onboardingId: UUID,
        submission: StepSubmission,
    ) {
        logger.debug {
            "savePendingStep [onboardingId: $onboardingId, stepId: ${submission.stepId}, " +
                "challengeId: ${submission.challengeId}]"
        }
        updateStatus(onboardingId, OnboardingStatus.IN_PROGRESS)
        saveSubmission(onboardingId, submission)
        logger.debug { "savePendingStep done" }
    }

    fun isChallengePassed(
        onboardingId: UUID,
        challengeId: UUID,
    ): Boolean {
        logger.debug { "isChallengePassed [onboardingId: $onboardingId, challengeId: $challengeId]" }
        val isPassed =
            dsl.fetchExists(
                STEP_SUBMISSIONS,
                STEP_SUBMISSIONS.ONBOARDING_ID
                    .eq(onboardingId)
                    .and(STEP_SUBMISSIONS.CHALLENGE_ID.eq(challengeId))
                    .and(STEP_SUBMISSIONS.STATUS.`in`(completingStatuses())),
            )
        logger.debug { "isChallengePassed returns $isPassed" }

        return isPassed
    }

    fun findPendingStep(
        onboardingId: UUID,
        challengeId: UUID,
    ): StepSubmission? {
        logger.debug { "findPendingStep [onboardingId: $onboardingId, challengeId: $challengeId]" }
        val latestSubmission =
            dsl
                .select(
                    STEP_SUBMISSIONS.STEP_ID,
                    STEP_SUBMISSIONS.INPUT,
                    STEP_SUBMISSIONS.STATUS,
                    STEP_SUBMISSIONS.CHALLENGE_ID,
                ).from(STEP_SUBMISSIONS)
                .where(STEP_SUBMISSIONS.ONBOARDING_ID.eq(onboardingId))
                .orderBy(STEP_SUBMISSIONS.ID.desc())
                .limit(1)
                .fetchOne()
        val pendingStep =
            latestSubmission
                ?.takeIf { it[STEP_SUBMISSIONS.STATUS] == SubmissionStatus.PENDING.name }
                ?.takeIf { it[STEP_SUBMISSIONS.CHALLENGE_ID] == challengeId }
                ?.let {
                    StepSubmission(
                        it[STEP_SUBMISSIONS.STEP_ID]!!,
                        SubmissionStatus.PENDING,
                        toObject(it[STEP_SUBMISSIONS.INPUT]!!),
                        challengeId = challengeId,
                    )
                }
        logger.debug { "findPendingStep returns ${pendingStep?.stepId}" }

        return pendingStep
    }

    @Transactional
    fun completePendingStep(
        onboardingId: UUID,
        challengeId: UUID,
        result: ObjectNode,
        onboardingStatus: OnboardingStatus,
    ) {
        logger.debug {
            "completePendingStep [onboardingId: $onboardingId, challengeId: $challengeId, " +
                "onboardingStatus: $onboardingStatus]"
        }
        val isCompleted = markCompleted(challengeId, result)
        if (isCompleted) updateStatus(onboardingId, onboardingStatus)
        logger.debug { "completePendingStep done [isCompleted: $isCompleted]" }
    }

    private fun markCompleted(
        challengeId: UUID,
        result: ObjectNode,
    ): Boolean =
        dsl
            .update(STEP_SUBMISSIONS)
            .set(STEP_SUBMISSIONS.STATUS, SubmissionStatus.COMPLETED.name)
            .set(STEP_SUBMISSIONS.RESULT, toJsonb(result))
            .where(
                STEP_SUBMISSIONS.CHALLENGE_ID
                    .eq(challengeId)
                    .and(STEP_SUBMISSIONS.STATUS.eq(SubmissionStatus.PENDING.name)),
            ).execute() == 1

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
                STEP_SUBMISSIONS.CHALLENGE_ID,
                STEP_SUBMISSIONS.RESPONSE,
            ).select(
                dsl
                    .select(
                        DSL.inline(onboardingId),
                        DSL.inline(submission.stepId),
                        nextSubmissionVersion,
                        DSL.inline(toJsonb(submission.input)),
                        DSL.inline(submission.status.name),
                        DSL.inline(submission.result?.let { toJsonb(it) }, STEP_SUBMISSIONS.RESULT),
                        DSL.inline(submission.challengeId, STEP_SUBMISSIONS.CHALLENGE_ID),
                        DSL.inline(submission.response?.let { toJsonb(it) }, STEP_SUBMISSIONS.RESPONSE),
                    ).from(STEP_SUBMISSIONS)
                    .where(
                        STEP_SUBMISSIONS.ONBOARDING_ID
                            .eq(onboardingId)
                            .and(STEP_SUBMISSIONS.STEP_ID.eq(submission.stepId)),
                    ),
            ).execute()
    }

    fun markFailed(onboardingId: UUID) = updateStatus(onboardingId, OnboardingStatus.FAILED)

    private fun updateStatus(
        onboardingId: UUID,
        status: OnboardingStatus,
    ) {
        val updatedCount =
            dsl
                .update(ONBOARDINGS)
                .set(ONBOARDINGS.STATUS, status.name)
                .where(
                    ONBOARDINGS.ID
                        .eq(onboardingId)
                        .and(ONBOARDINGS.STATUS.eq(OnboardingStatus.IN_PROGRESS.name)),
                ).execute()
        if (updatedCount == 0) throw OnboardingEndedException()
    }

    fun completedSteps(onboardingId: UUID): List<CompletedStep> {
        logger.debug { "completedSteps [onboardingId: $onboardingId]" }
        val completedSteps =
            dsl
                .select(
                    STEP_SUBMISSIONS.STEP_ID,
                    STEP_SUBMISSIONS.INPUT,
                    STEP_SUBMISSIONS.RESULT,
                    STEP_SUBMISSIONS.RESPONSE,
                ).from(STEP_SUBMISSIONS)
                .where(
                    STEP_SUBMISSIONS.ONBOARDING_ID
                        .eq(onboardingId)
                        .and(STEP_SUBMISSIONS.STATUS.`in`(completingStatuses())),
                ).orderBy(STEP_SUBMISSIONS.ID)
                .fetch {
                    CompletedStep(
                        it[STEP_SUBMISSIONS.STEP_ID]!!,
                        toObject(it[STEP_SUBMISSIONS.INPUT]!!),
                        it[STEP_SUBMISSIONS.RESULT]?.let(::toObject),
                        it[STEP_SUBMISSIONS.RESPONSE]?.let(::toObject),
                    )
                }
        logger.debug { "completedSteps returns ${completedSteps.map { it.stepId }}" }

        return completedSteps
    }

    private fun completingStatuses(): List<String> =
        SubmissionStatus.entries.filter { it.completesStep }.map { it.name }

    private fun toJsonb(json: ObjectNode): JSONB = JSONB.valueOf(json.toString())

    private fun toObject(jsonb: JSONB): ObjectNode = jacksonObjectMapper().readTree(jsonb.data()) as ObjectNode
}
