package onboarding.bff.core.onboarding

import com.fasterxml.jackson.databind.node.ObjectNode
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance
import onboarding.bff.core.exceptions.OnboardingNotFoundException
import onboarding.bff.core.exceptions.StepNotAllowedException
import onboarding.bff.core.exceptions.StepTypeNotSupportedException
import onboarding.bff.core.flow.COMPLETE_ONBOARDING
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
        val expiresAt = Instant.now().plus(sessionConfig.lifetime())
        val onboardingId = onboardingRepository.create(flowType, expiresAt)
        addToLogContext(onboardingId)
        val sessionJwt = sessionJwtCodec.issue(onboardingId, expiresAt)
        return OnboardingNextStep(onboardingId, sessionJwt, flowResolver.resolveNextStep(flow, emptyList()))
    }

    fun resumeOnboarding(sessionJwt: String): OnboardingNextStep {
        val onboardingId = sessionJwtCodec.onboardingIdFrom(sessionJwt)
        addToLogContext(onboardingId)
        val onboarding = findOnboarding(onboardingId)
        val flow = flowRegistry.getByType(onboarding.flowType)
        val completedStepHistory = onboardingRepository.completedStepHistory(onboardingId)
        return toOnboardingNextStep(onboarding, flowResolver.resolveNextStep(flow, completedStepHistory))
    }

    fun submitStep(
        sessionJwt: String,
        submittedStepId: String,
        userInput: ObjectNode,
    ): OnboardingNextStep {
        val onboardingId = sessionJwtCodec.onboardingIdFrom(sessionJwt)
        addToLogContext(onboardingId)
        val onboarding = findOnboarding(onboardingId)
        val flow = flowRegistry.getByType(onboarding.flowType)
        val completedStepHistory = onboardingRepository.completedStepHistory(onboardingId)
        val expectedStep = flowResolver.resolveNextStep(flow, completedStepHistory)
        val effectiveHistory = flowResolver.effectiveHistory(completedStepHistory)
        val canSubmit = submittedStepId == expectedStep.id || submittedStepId in effectiveHistory
        if (!canSubmit) throw StepNotAllowedException(submittedStepId)

        val submittedStep = flow.steps.first { it.id == submittedStepId }
        val stepHandler =
            stepHandlers.firstOrNull { it.stepType == submittedStep.type }
                ?: throw StepTypeNotSupportedException(submittedStep.type)
        stepHandler.handle(submittedStep, userInput)

        val nextStep = flowResolver.resolveNextStep(flow, completedStepHistory + submittedStepId)
        onboardingRepository.saveCompletedStep(
            onboardingId,
            submittedStepId,
            userInput,
            completesOnboarding = nextStep.type == COMPLETE_ONBOARDING,
        )
        return toOnboardingNextStep(onboarding, nextStep)
    }

    private fun findOnboarding(onboardingId: UUID): Onboarding =
        onboardingRepository.findById(onboardingId) ?: throw OnboardingNotFoundException()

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
