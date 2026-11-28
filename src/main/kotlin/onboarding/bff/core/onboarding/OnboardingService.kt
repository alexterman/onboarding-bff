package onboarding.bff.core.onboarding

import com.fasterxml.jackson.databind.node.ObjectNode
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance
import onboarding.bff.core.exceptions.OnboardingNotFoundException
import onboarding.bff.core.exceptions.StepNotAllowedException
import onboarding.bff.core.exceptions.StepTypeNotSupportedException
import onboarding.bff.core.flow.COMPLETE_ONBOARDING
import onboarding.bff.core.flow.Flow
import onboarding.bff.core.flow.FlowRegistry
import onboarding.bff.core.flow.FlowResolver
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.core.steps.StepHandler
import onboarding.bff.persistence.Onboarding
import onboarding.bff.persistence.OnboardingRepository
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
) {
    fun startOnboarding(flowType: String): OnboardingNextStep {
        val flow = flowRegistry.getByType(flowType)
        val firstStep = flowResolver.resolveNextStep(flow, emptyList())

        val expiresAt = Instant.now().plus(sessionConfig.lifetime())
        val onboardingId = onboardingRepository.create(flowType, expiresAt)
        addToLogContext(onboardingId)

        val sessionJwt = sessionJwtCodec.issue(onboardingId, expiresAt)
        return OnboardingNextStep(onboardingId, sessionJwt, firstStep)
    }

    fun resumeOnboarding(sessionJwt: String): OnboardingNextStep {
        val onboardingId = onboardingIdFromSession(sessionJwt)
        val onboarding = findOnboarding(onboardingId)

        val flow = flowRegistry.getByType(onboarding.flowType)
        val nextStep = flowResolver.resolveNextStep(flow, effectiveHistoryOf(onboardingId))

        return toOnboardingNextStep(onboarding, nextStep)
    }

    fun submitStep(
        sessionJwt: String,
        submittedStepId: String,
        userInput: ObjectNode,
    ): OnboardingNextStep {
        val onboardingId = onboardingIdFromSession(sessionJwt)
        val onboarding = findOnboarding(onboardingId)

        val effectiveHistory = effectiveHistoryOf(onboardingId)
        val flow = flowRegistry.getByType(onboarding.flowType)
        checkStepCanBeSubmitted(flow, effectiveHistory, submittedStepId)

        handleStep(flow, submittedStepId, userInput)

        val nextStep = saveStepAndResolveNext(onboardingId, flow, effectiveHistory, submittedStepId, userInput)
        return toOnboardingNextStep(onboarding, nextStep)
    }

    private fun onboardingIdFromSession(sessionJwt: String): UUID {
        val onboardingId = sessionJwtCodec.onboardingIdFrom(sessionJwt)
        addToLogContext(onboardingId)
        return onboardingId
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
    ) {
        val submittedStep = flow.steps.first { it.id == submittedStepId }
        val stepHandler =
            stepHandlers.firstOrNull { it.stepType == submittedStep.type }
                ?: throw StepTypeNotSupportedException(submittedStep.type)
        stepHandler.handle(submittedStep, userInput)
    }

    private fun saveStepAndResolveNext(
        onboardingId: UUID,
        flow: Flow,
        effectiveHistory: List<String>,
        submittedStepId: String,
        userInput: ObjectNode,
    ): StepDefinition {
        val newHistory = flowResolver.effectiveHistory(effectiveHistory + submittedStepId)
        val nextStep = flowResolver.resolveNextStep(flow, newHistory)

        onboardingRepository.saveCompletedStep(
            onboardingId,
            submittedStepId,
            userInput,
            completesOnboarding = nextStep.type == COMPLETE_ONBOARDING,
        )
        return nextStep
    }

    private fun findOnboarding(onboardingId: UUID): Onboarding =
        onboardingRepository.findById(onboardingId) ?: throw OnboardingNotFoundException()

    private fun effectiveHistoryOf(onboardingId: UUID): List<String> =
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
            nextStep,
        )

    private fun addToLogContext(onboardingId: UUID) {
        MDC.put("onboardingId", onboardingId.toString())
    }
}
