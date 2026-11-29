package onboarding.bff.core.onboarding

import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance
import onboarding.bff.core.exceptions.ChallengeNotSupportedException
import onboarding.bff.core.exceptions.OnboardingEndedException
import onboarding.bff.core.exceptions.OnboardingNotFoundException
import onboarding.bff.core.exceptions.StepNotAllowedException
import onboarding.bff.core.exceptions.StepTypeNotSupportedException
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
import java.time.Instant
import java.util.UUID

private val logger = KotlinLogging.logger {}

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

        val submission = handleStep(flow, submittedStepId, userInput)

        val updatedHistory = flowResolver.effectiveHistory(effectiveHistory + submittedStepId)
        val nextStep = flowResolver.resolveNextStep(flow, updatedHistory)

        val onboardingStatus = toOnboardingStatus(nextStep)
        onboardingRepository.saveCompletedStep(onboardingId, submission, onboardingStatus)

        logger.debug { "submitStep returns [nextStep: ${nextStep.id}, onboardingStatus: $onboardingStatus]" }
        return toOnboardingNextStep(onboarding, nextStep)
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

    private fun handleStep(
        flow: Flow,
        submittedStepId: String,
        userInput: ObjectNode,
    ): StepSubmission {
        val submittedStep = flow.steps.first { it.id == submittedStepId }
        if (submittedStep.challenge != null) throw ChallengeNotSupportedException(submittedStep.id)

        val stepHandler =
            stepHandlers.firstOrNull { it.stepType == submittedStep.type }
                ?: throw StepTypeNotSupportedException(submittedStep.type)
        return stepHandler.handle(submittedStep, userInput)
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
    ): OnboardingNextStep =
        OnboardingNextStep(
            onboarding.onboardingId,
            sessionJwtCodec.issue(
                onboarding.onboardingId,
                onboarding.expiresAt,
            ),
            nextStep,
        )
}
