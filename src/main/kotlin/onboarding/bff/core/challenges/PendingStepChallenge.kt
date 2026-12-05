package onboarding.bff.core.challenges

import onboarding.bff.core.flow.ChallengeOption
import onboarding.bff.core.flow.Flow
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.core.integrations.IntegrationContext
import onboarding.bff.persistence.Onboarding
import onboarding.bff.persistence.StepSubmission
import java.util.UUID

data class PendingStepChallenge(
    val onboarding: Onboarding,
    val flow: Flow,
    val step: StepDefinition,
    val option: ChallengeOption,
    val submission: StepSubmission,
) {
    fun buildChallengeCall(challengeId: UUID): ChallengeCall =
        ChallengeCall(
            challengeId,
            option,
            submission.input,
            IntegrationContext(onboarding.onboardingId, onboarding.flowType, onboarding.flowVersion),
        )
}
