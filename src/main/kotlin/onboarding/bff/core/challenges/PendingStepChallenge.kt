package onboarding.bff.core.challenges

import onboarding.bff.core.flow.ChallengeOption
import onboarding.bff.core.flow.Flow
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.persistence.Onboarding
import onboarding.bff.persistence.StepSubmission

data class PendingStepChallenge(
    val onboarding: Onboarding,
    val flow: Flow,
    val step: StepDefinition,
    val option: ChallengeOption,
    val submission: StepSubmission,
)
