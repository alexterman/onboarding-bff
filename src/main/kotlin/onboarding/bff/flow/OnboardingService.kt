package onboarding.bff.flow

import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.persistence.SessionRepository
import onboarding.bff.security.SessionConfig
import onboarding.bff.security.SessionTokens
import java.time.Instant
import java.util.UUID

class UnknownFlowTypeException(flowType: String) : RuntimeException("Unknown flow type '$flowType'")

class InvalidSessionException : RuntimeException("Session is missing, invalid or expired")

data class OnboardingProgress(val onboardingId: UUID, val sessionJwt: String, val nextStep: StepDefinition)

@ApplicationScoped
class OnboardingService(
    private val flowRegistry: FlowRegistry,
    private val sessionRepository: SessionRepository,
    private val sessionTokens: SessionTokens,
    private val sessionConfig: SessionConfig,
    private val flowResolver: FlowResolver,
) {
    fun startOnboarding(flowType: String): OnboardingProgress {
        val flow = flowRegistry.findByType(flowType) ?: throw UnknownFlowTypeException(flowType)
        val sessionExpiresAt = Instant.now().plus(sessionConfig.lifetime())
        val onboardingId = sessionRepository.startSession(flowType, sessionExpiresAt)
        val sessionJwt = sessionTokens.issueSessionJwt(onboardingId, sessionExpiresAt)
        return OnboardingProgress(onboardingId, sessionJwt, flowResolver.resolveNextStep(flow, emptyList()))
    }

    fun resumeOnboarding(sessionJwt: String): OnboardingProgress {
        val onboardingId = sessionTokens.onboardingIdFrom(sessionJwt) ?: throw InvalidSessionException()
        val session = sessionRepository.findUnexpiredSession(onboardingId) ?: throw InvalidSessionException()
        val flow = flowRegistry.findByType(session.flowType) ?: throw InvalidSessionException()
        val completedStepHistory = sessionRepository.completedStepHistory(onboardingId)
        val refreshedSessionJwt = sessionTokens.issueSessionJwt(onboardingId, session.expiresAt)
        return OnboardingProgress(onboardingId, refreshedSessionJwt, flowResolver.resolveNextStep(flow, completedStepHistory))
    }
}
