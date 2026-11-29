package onboarding.bff.core.steps

import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.challenges.ChallengeProviders
import onboarding.bff.core.challenges.ChallengeStatus
import onboarding.bff.core.flow.CHALLENGE
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.persistence.StepSubmission
import onboarding.bff.persistence.SubmissionStatus

private val logger = KotlinLogging.logger {}

@ApplicationScoped
class ChallengeStepHandler(
    private val inputValidator: StepInputValidator,
    private val challengeProviders: ChallengeProviders,
) : StepHandler {
    override val stepType = CHALLENGE

    override fun handle(
        step: StepDefinition,
        userInput: ObjectNode,
    ): StepSubmission {
        inputValidator.validate(step, userInput)

        val provider = challengeProviders.get(checkNotNull(step.provider))
        val result = provider.verify(step, userInput)

        return StepSubmission(
            step.id,
            toSubmissionStatus(step, result.status),
            JsonNodeFactory.instance.objectNode(),
            result.details,
        )
    }

    private fun toSubmissionStatus(
        step: StepDefinition,
        challengeStatus: ChallengeStatus,
    ): SubmissionStatus =
        when (challengeStatus) {
            ChallengeStatus.PASSED -> SubmissionStatus.COMPLETED
            ChallengeStatus.FAILED -> SubmissionStatus.FAILED
            ChallengeStatus.ERROR -> toErrorStatus(step)
        }

    private fun toErrorStatus(step: StepDefinition): SubmissionStatus {
        if (!step.passThroughOnTechnicalError) return SubmissionStatus.ERROR

        logger.warn { "Passing through a challenge after a technical error [stepId: ${step.id}]" }
        return SubmissionStatus.PASSED_THROUGH
    }
}
