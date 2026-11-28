package onboarding.bff.flow

import com.fasterxml.jackson.databind.node.ObjectNode
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Any
import jakarta.enterprise.inject.Instance
import onboarding.bff.persistence.OnboardingSession
import onboarding.bff.persistence.SessionRepository
import onboarding.bff.security.SessionConfig
import onboarding.bff.security.SessionTokens
import onboarding.bff.steps.StepHandler
import org.jboss.logging.MDC
import java.time.Instant
import java.util.UUID

class UnknownFlowTypeException(
    flowType: String,
) : RuntimeException("Unknown flow type '$flowType'")

class InvalidSessionException : RuntimeException("Session is missing, invalid or expired")

class StepNotAllowedException(
    stepId: String,
) : RuntimeException("Step '$stepId' is not the next step")

class InvalidInputException(
    stepId: String,
) : RuntimeException("Input for step '$stepId' does not match its schema")

class StepTypeNotSupportedException(
    stepType: String,
) : RuntimeException("Step type '$stepType' cannot be submitted yet")

data class OnboardingNextStep(
    val onboardingId: UUID,
    val sessionJwt: String,
    val nextStep: StepDefinition,
)

private data class ActiveOnboarding(
    val onboardingId: UUID,
    val session: OnboardingSession,
    val flow: FlowDefinition,
)

@ApplicationScoped
class OnboardingService(
    private val flowRegistry: FlowRegistry,
    private val sessionRepository: SessionRepository,
    private val sessionTokens: SessionTokens,
    private val sessionConfig: SessionConfig,
    private val flowResolver: FlowResolver,
    @Any private val stepHandlers: Instance<StepHandler>,
) {
    fun startOnboarding(flowType: String): OnboardingNextStep {
        val flow = flowRegistry.getByType(flowType)
        val sessionExpiresAt = Instant.now().plus(sessionConfig.lifetime())
        val onboardingId = sessionRepository.startSession(flowType, sessionExpiresAt)
        addToLogContext(onboardingId)
        val sessionJwt = sessionTokens.issueSessionJwt(onboardingId, sessionExpiresAt)
        return OnboardingNextStep(onboardingId, sessionJwt, flowResolver.resolveNextStep(flow, emptyList()))
    }

    fun resumeOnboarding(sessionJwt: String): OnboardingNextStep {
        val onboarding = findActiveOnboarding(sessionJwt)
        val completedStepHistory = sessionRepository.completedStepHistory(onboarding.onboardingId)
        return toOnboardingNextStep(onboarding, flowResolver.resolveNextStep(onboarding.flow, completedStepHistory))
    }

    fun submitStep(
        sessionJwt: String,
        submittedStepId: String,
        userInput: ObjectNode,
    ): OnboardingNextStep {
        val onboarding = findActiveOnboarding(sessionJwt)
        val completedStepHistory = sessionRepository.completedStepHistory(onboarding.onboardingId)
        val expectedStep = flowResolver.resolveNextStep(onboarding.flow, completedStepHistory)
        val validCompletedSteps = flowResolver.validCompletedSteps(completedStepHistory)
        if (submittedStepId != expectedStep.id &&
            submittedStepId !in validCompletedSteps
        ) {
            throw StepNotAllowedException(submittedStepId)
        }

        val submittedStep = onboarding.flow.steps.first { it.id == submittedStepId }
        val stepHandler =
            stepHandlers.firstOrNull { it.stepType == submittedStep.type }
                ?: throw StepTypeNotSupportedException(submittedStep.type)
        stepHandler.handle(submittedStep, userInput)

        val nextStep = flowResolver.resolveNextStep(onboarding.flow, completedStepHistory + submittedStepId)
        sessionRepository.recordCompletedSubmission(
            onboarding.onboardingId,
            submittedStepId,
            userInput,
            completesOnboarding = nextStep.type == COMPLETE_ONBOARDING,
        )
        return toOnboardingNextStep(onboarding, nextStep)
    }

    private fun findActiveOnboarding(sessionJwt: String): ActiveOnboarding {
        val onboardingId = sessionTokens.onboardingIdFrom(sessionJwt) ?: throw InvalidSessionException()
        addToLogContext(onboardingId)
        val session = sessionRepository.findUnexpiredSession(onboardingId) ?: throw InvalidSessionException()
        val flow = flowRegistry.getByType(session.flowType)
        return ActiveOnboarding(onboardingId, session, flow)
    }

    private fun toOnboardingNextStep(
        onboarding: ActiveOnboarding,
        nextStep: StepDefinition,
    ): OnboardingNextStep =
        OnboardingNextStep(
            onboarding.onboardingId,
            sessionTokens.issueSessionJwt(
                onboarding.onboardingId,
                onboarding.session.expiresAt,
            ),
            nextStep,
        )

    private fun addToLogContext(onboardingId: UUID) {
        MDC.put("onboardingId", onboardingId.toString())
    }
}
