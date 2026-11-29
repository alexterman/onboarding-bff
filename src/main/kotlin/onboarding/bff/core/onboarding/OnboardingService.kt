package onboarding.bff.core.onboarding

import com.fasterxml.jackson.databind.node.ObjectNode
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance
import onboarding.bff.core.challenges.ChallengeProviders
import onboarding.bff.core.exceptions.ChallengeFailedException
import onboarding.bff.core.exceptions.ChallengeUnavailableException
import onboarding.bff.core.exceptions.OnboardingEndedException
import onboarding.bff.core.exceptions.OnboardingNotFoundException
import onboarding.bff.core.exceptions.StepNotAllowedException
import onboarding.bff.core.exceptions.StepTypeNotSupportedException
import onboarding.bff.core.flow.CHALLENGE
import onboarding.bff.core.flow.COMPLETE_ONBOARDING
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
import org.jboss.logging.MDC
import java.time.Instant
import java.util.UUID

data class OnboardingNextStep(
    val onboardingId: UUID,
    val sessionJwt: String,
    val nextStep: StepDefinition,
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
    fun startOnboarding(flowType: String): OnboardingNextStep {
        val flow = flowRegistry.getNewestFlow(flowType)
        val firstStep = flowResolver.resolveNextStep(flow, emptyList())

        val expiresAt = Instant.now().plus(sessionConfig.lifetime())
        val onboardingId = onboardingRepository.create(flowType, flow.version, expiresAt)
        addToLogContext(onboardingId)

        val sessionJwt = sessionJwtCodec.issue(onboardingId, expiresAt)
        return OnboardingNextStep(onboardingId, sessionJwt, withPublicSettings(firstStep))
    }

    fun resumeOnboarding(sessionJwt: String): OnboardingNextStep {
        val onboardingId = onboardingIdFromSession(sessionJwt)
        val onboarding = findOnboarding(onboardingId)

        val flow = flowRegistry.getFlow(onboarding.flowType, onboarding.flowVersion)
        val nextStep = flowResolver.resolveNextStep(flow, loadEffectiveHistory(onboardingId))

        return toOnboardingNextStep(onboarding, nextStep)
    }

    fun submitStep(
        sessionJwt: String,
        submittedStepId: String,
        userInput: ObjectNode,
    ): OnboardingNextStep {
        val onboardingId = onboardingIdFromSession(sessionJwt)
        val onboarding = findOnboarding(onboardingId)
        checkOnboardingIsInProgress(onboarding)

        val effectiveHistory = loadEffectiveHistory(onboardingId)
        val flow = flowRegistry.getFlow(onboarding.flowType, onboarding.flowVersion)
        checkStepCanBeSubmitted(flow, effectiveHistory, submittedStepId)

        val submission = handleStep(flow, submittedStepId, userInput)
        saveAndRefuseUncompletedStep(onboardingId, submission)

        val updatedHistory = flowResolver.effectiveHistory(effectiveHistory + submittedStepId)
        val nextStep = flowResolver.resolveNextStep(flow, updatedHistory)

        onboardingRepository.saveCompletedStep(onboardingId, submission, toOnboardingStatus(nextStep))

        return toOnboardingNextStep(onboarding, nextStep)
    }

    private fun onboardingIdFromSession(sessionJwt: String): UUID {
        val onboardingId = sessionJwtCodec.onboardingIdFrom(sessionJwt)
        addToLogContext(onboardingId)
        return onboardingId
    }

    private fun checkOnboardingIsInProgress(onboarding: Onboarding) {
        if (onboarding.status != OnboardingStatus.IN_PROGRESS) throw OnboardingEndedException()
    }

    private fun checkStepCanBeSubmitted(
        flow: Flow,
        effectiveHistory: List<String>,
        submittedStepId: String,
    ) {
        val expectedStep = flowResolver.resolveNextStep(flow, effectiveHistory)
        val canSubmit = submittedStepId == expectedStep.id || submittedStepId in effectiveHistory
        if (!canSubmit) throw StepNotAllowedException(submittedStepId)
    }

    private fun handleStep(
        flow: Flow,
        submittedStepId: String,
        userInput: ObjectNode,
    ): StepSubmission {
        val submittedStep = flow.steps.first { it.id == submittedStepId }
        val stepHandler =
            stepHandlers.firstOrNull { it.stepType == submittedStep.type }
                ?: throw StepTypeNotSupportedException(submittedStep.type)
        return stepHandler.handle(submittedStep, userInput)
    }

    private fun saveAndRefuseUncompletedStep(
        onboardingId: UUID,
        submission: StepSubmission,
    ) {
        if (submission.status.completesStep) return

        onboardingRepository.saveSubmission(onboardingId, submission)
        if (submission.status == SubmissionStatus.FAILED) throw ChallengeFailedException(submission.stepId)
        throw ChallengeUnavailableException(submission.stepId)
    }

    private fun toOnboardingStatus(step: StepDefinition): OnboardingStatus =
        when (step.type) {
            COMPLETE_ONBOARDING -> OnboardingStatus.COMPLETED
            REJECT_ONBOARDING -> OnboardingStatus.REJECTED
            else -> OnboardingStatus.IN_PROGRESS
        }

    private fun findOnboarding(onboardingId: UUID): Onboarding =
        onboardingRepository.findById(onboardingId) ?: throw OnboardingNotFoundException()

    private fun loadEffectiveHistory(onboardingId: UUID): List<String> =
        flowResolver.effectiveHistory(onboardingRepository.completedStepHistory(onboardingId))

    private fun toOnboardingNextStep(
        onboarding: Onboarding,
        nextStep: StepDefinition,
    ): OnboardingNextStep =
        OnboardingNextStep(
            onboarding.onboardingId,
            sessionJwtCodec.issue(
                onboarding.onboardingId,
                onboarding.expiresAt,
            ),
            withPublicSettings(nextStep),
        )

    private fun withPublicSettings(step: StepDefinition): StepDefinition {
        if (step.type != CHALLENGE) return step

        val provider = challengeProviders.get(checkNotNull(step.provider))
        return step.copy(config = provider.publicSettings())
    }

    private fun addToLogContext(onboardingId: UUID) {
        MDC.put("onboardingId", onboardingId.toString())
    }
}
