package onboarding.bff.core.onboarding

import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance
import onboarding.bff.core.challenges.ChallengeProviders
import onboarding.bff.core.challenges.ChallengeStatus
import onboarding.bff.core.exceptions.ChallengeFailedException
import onboarding.bff.core.exceptions.ChallengeNotSupportedException
import onboarding.bff.core.exceptions.OnboardingEndedException
import onboarding.bff.core.exceptions.OnboardingNotFoundException
import onboarding.bff.core.exceptions.StepNotAllowedException
import onboarding.bff.core.exceptions.StepTypeNotSupportedException
import onboarding.bff.core.flow.COMPLETE_ONBOARDING
import onboarding.bff.core.flow.Challenge
import onboarding.bff.core.flow.ChallengeOption
import onboarding.bff.core.flow.Flow
import onboarding.bff.core.flow.FlowRegistry
import onboarding.bff.core.flow.FlowResolver
import onboarding.bff.core.flow.REJECT_ONBOARDING
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.core.steps.StepHandler
import onboarding.bff.persistence.Onboarding
import onboarding.bff.persistence.OnboardingRepository
import onboarding.bff.persistence.OnboardingStatus
import onboarding.bff.persistence.StepSubmission
import onboarding.bff.persistence.SubmissionStatus
import onboarding.bff.security.SessionConfig
import onboarding.bff.security.SessionJwtCodec
import java.time.Instant
import java.util.UUID

private val logger = KotlinLogging.logger {}

data class OnboardingNextStep(
    val onboardingId: UUID,
    val sessionJwt: String,
    val nextStep: StepDefinition,
    val challenge: StepChallenge? = null,
)

enum class ChallengeAction {
    INITIATE,
    CONFIRM,
}

data class StepChallenge(
    val challengeId: UUID,
    val next: ChallengeAction,
    val challengeTypes: List<String>? = null,
    val data: ObjectNode? = null,
)

private data class PendingChallenge(
    val onboarding: Onboarding,
    val flow: Flow,
    val step: StepDefinition,
    val option: ChallengeOption,
)

@ApplicationScoped
class OnboardingService(
    private val flowRegistry: FlowRegistry,
    private val onboardingRepository: OnboardingRepository,
    private val sessionJwtCodec: SessionJwtCodec,
    private val sessionConfig: SessionConfig,
    private val flowResolver: FlowResolver,
    private val stepHandlers: Instance<StepHandler>,
    private val challengeProviders: ChallengeProviders,
) {
    fun startOnboarding(
        onboardingId: UUID,
        flowType: String,
    ): OnboardingNextStep {
        logger.debug { "startOnboarding [flowType: $flowType]" }
        val flow = flowRegistry.getNewestFlow(flowType)
        val nextStep = flowResolver.resolveNextStep(flow, listOf(flow.startStep.id))

        val expiresAt = Instant.now().plus(sessionConfig.lifetime())
        onboardingRepository.create(
            onboardingId,
            flowType,
            flow.version,
            expiresAt,
            completedStartStep(flow),
            toOnboardingStatus(nextStep),
        )

        val sessionJwt = sessionJwtCodec.issue(onboardingId, expiresAt)
        logger.debug { "startOnboarding returns [nextStep: ${nextStep.id}]" }
        return OnboardingNextStep(onboardingId, sessionJwt, nextStep)
    }

    fun resumeOnboarding(onboardingId: UUID): OnboardingNextStep {
        logger.debug { "resumeOnboarding" }
        val onboarding = findOnboarding(onboardingId)

        val flow = flowRegistry.getFlow(onboarding.flowType, onboarding.flowVersion)
        val nextStep = flowResolver.resolveNextStep(flow, loadEffectiveHistory(onboardingId))

        logger.debug { "resumeOnboarding returns [nextStep: ${nextStep.id}]" }
        return toOnboardingNextStep(onboarding, nextStep)
    }

    fun submitStep(
        onboardingId: UUID,
        submittedStepId: String,
        userInput: ObjectNode,
    ): OnboardingNextStep {
        logger.debug {
            "submitStep [stepId: $submittedStepId, inputFields: ${userInput.fieldNames().asSequence().toList()}]"
        }
        val onboarding = findOnboarding(onboardingId)
        checkOnboardingIsInProgress(onboarding)

        val effectiveHistory = loadEffectiveHistory(onboardingId)
        val flow = flowRegistry.getFlow(onboarding.flowType, onboarding.flowVersion)
        checkStepCanBeSubmitted(flow, effectiveHistory, submittedStepId)

        val submittedStep = flow.steps.first { it.id == submittedStepId }
        checkChallengeIsSupported(submittedStep)
        val submission = handleStep(submittedStep, userInput)

        if (submittedStep.challenge != null) {
            return startChallenge(onboarding, submittedStep, submittedStep.challenge, submission)
        }

        val updatedHistory = flowResolver.effectiveHistory(effectiveHistory + submittedStepId)
        val nextStep = flowResolver.resolveNextStep(flow, updatedHistory)

        val onboardingStatus = toOnboardingStatus(nextStep)
        onboardingRepository.saveCompletedStep(onboardingId, submission, onboardingStatus)

        logger.debug { "submitStep returns [nextStep: ${nextStep.id}, onboardingStatus: $onboardingStatus]" }
        return toOnboardingNextStep(onboarding, nextStep)
    }

    fun initiateChallenge(
        onboardingId: UUID,
        challengeId: UUID,
        challengeType: String,
    ): OnboardingNextStep {
        logger.debug { "initiateChallenge [challengeId: $challengeId, challengeType: $challengeType]" }
        val pending = findPendingChallenge(onboardingId, challengeId)
        if (pending.option.type != challengeType) {
            throw ChallengeFailedException("type '$challengeType' is not an option of step '${pending.step.id}'")
        }

        val data = challengeProviders.get(pending.option.provider).initiate(challengeId)
        val challenge = StepChallenge(challengeId, ChallengeAction.CONFIRM, data = data)

        logger.debug { "initiateChallenge returns [stepId: ${pending.step.id}, next: ${challenge.next}]" }
        return toOnboardingNextStep(pending.onboarding, pending.step, challenge)
    }

    fun confirmChallenge(
        onboardingId: UUID,
        challengeId: UUID,
        proof: ObjectNode,
    ): OnboardingNextStep {
        logger.debug { "confirmChallenge [challengeId: $challengeId]" }
        val pending = findPendingChallenge(onboardingId, challengeId)

        val result = challengeProviders.get(pending.option.provider).confirm(challengeId, proof)
        if (result.status != ChallengeStatus.PASSED) {
            throw ChallengeFailedException("provider answered ${result.status}")
        }

        val updatedHistory = flowResolver.effectiveHistory(loadEffectiveHistory(onboardingId) + pending.step.id)
        val nextStep = flowResolver.resolveNextStep(pending.flow, updatedHistory)

        val onboardingStatus = toOnboardingStatus(nextStep)
        val isCompleted =
            onboardingRepository.completePendingStep(onboardingId, challengeId, result.details, onboardingStatus)
        if (!isCompleted) throw ChallengeFailedException("challenge is no longer pending")

        logger.debug { "confirmChallenge returns [nextStep: ${nextStep.id}, onboardingStatus: $onboardingStatus]" }
        return toOnboardingNextStep(pending.onboarding, nextStep)
    }

    private fun startChallenge(
        onboarding: Onboarding,
        step: StepDefinition,
        challenge: Challenge,
        submission: StepSubmission,
    ): OnboardingNextStep {
        val challengeId = UUID.randomUUID()
        val pendingSubmission = submission.copy(status = SubmissionStatus.PENDING, challengeId = challengeId)
        onboardingRepository.savePendingStep(onboarding.onboardingId, pendingSubmission)

        val challengeTypes = challenge.options.map { it.type }
        val stepChallenge = StepChallenge(challengeId, ChallengeAction.INITIATE, challengeTypes)

        logger.debug { "submitStep returns [stepId: ${step.id}, next: ${stepChallenge.next}]" }
        return toOnboardingNextStep(onboarding, step, stepChallenge)
    }

    private fun findPendingChallenge(
        onboardingId: UUID,
        challengeId: UUID,
    ): PendingChallenge {
        val onboarding = findOnboarding(onboardingId)
        checkOnboardingIsInProgress(onboarding)

        val stepId =
            onboardingRepository.findPendingStepId(onboardingId, challengeId)
                ?: throw ChallengeFailedException("challenge '$challengeId' is not pending")

        val flow = flowRegistry.getFlow(onboarding.flowType, onboarding.flowVersion)
        val step = flow.steps.first { it.id == stepId }
        val option = checkNotNull(step.challenge).options.single()

        return PendingChallenge(onboarding, flow, step, option)
    }

    private fun completedStartStep(flow: Flow): StepSubmission =
        StepSubmission(flow.startStep.id, SubmissionStatus.COMPLETED, JsonNodeFactory.instance.objectNode())

    private fun checkOnboardingIsInProgress(onboarding: Onboarding) {
        if (onboarding.status != OnboardingStatus.IN_PROGRESS) throw OnboardingEndedException()
    }

    private fun checkStepCanBeSubmitted(
        flow: Flow,
        effectiveHistory: List<String>,
        submittedStepId: String,
    ) {
        val expectedStep = flowResolver.resolveNextStep(flow, effectiveHistory)
        val isNextOrCompleted = submittedStepId == expectedStep.id || submittedStepId in effectiveHistory
        val canSubmit = isNextOrCompleted && submittedStepId != flow.startStep.id
        if (!canSubmit) throw StepNotAllowedException(submittedStepId)
    }

    private fun checkChallengeIsSupported(step: StepDefinition) {
        val optionCount = step.challenge?.options?.size ?: 0
        if (optionCount > 1) throw ChallengeNotSupportedException(step.id)
    }

    private fun handleStep(
        step: StepDefinition,
        userInput: ObjectNode,
    ): StepSubmission {
        val stepHandler =
            stepHandlers.firstOrNull { it.stepType == step.type }
                ?: throw StepTypeNotSupportedException(step.type)
        return stepHandler.handle(step, userInput)
    }

    private fun toOnboardingStatus(step: StepDefinition): OnboardingStatus =
        when (step.type) {
            COMPLETE_ONBOARDING -> OnboardingStatus.COMPLETED
            REJECT_ONBOARDING -> OnboardingStatus.REJECTED
            else -> OnboardingStatus.IN_PROGRESS
        }

    private fun findOnboarding(onboardingId: UUID): Onboarding =
        onboardingRepository.findById(onboardingId) ?: throw OnboardingNotFoundException()

    private fun loadEffectiveHistory(onboardingId: UUID): List<String> {
        val completedStepHistory = onboardingRepository.completedStepHistory(onboardingId)
        val effectiveHistory = flowResolver.effectiveHistory(completedStepHistory)

        return effectiveHistory
    }

    private fun toOnboardingNextStep(
        onboarding: Onboarding,
        nextStep: StepDefinition,
        challenge: StepChallenge? = null,
    ): OnboardingNextStep =
        OnboardingNextStep(
            onboarding.onboardingId,
            sessionJwtCodec.issue(
                onboarding.onboardingId,
                onboarding.expiresAt,
            ),
            nextStep,
            challenge,
        )
}
