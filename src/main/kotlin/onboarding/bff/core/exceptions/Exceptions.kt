package onboarding.bff.core.exceptions

import java.util.UUID

class InvalidFlowException(
    val problems: List<String>,
) : RuntimeException("Invalid flow configuration:\n" + problems.joinToString("\n") { " - $it" })

class UnknownFlowTypeException(
    flowType: String,
) : RuntimeException("Unknown flow type '$flowType'")

class InvalidSessionException(
    reason: String,
) : RuntimeException("Session is missing, invalid or expired: $reason")

class OnboardingNotFoundException : RuntimeException("Onboarding not found")

class StepNotAllowedException(
    stepId: String,
) : RuntimeException("Step '$stepId' is not the next step")

class OnboardingEndedException : RuntimeException("Onboarding has already ended")

class InvalidInputException(
    stepId: String,
) : RuntimeException("Input for step '$stepId' does not match its schema")

class InputTooLargeException(
    maximumBytes: Int,
) : RuntimeException("The first step's input is over $maximumBytes bytes")

open class IntegrationUnavailableException(
    reason: String,
) : RuntimeException("Integration failed: $reason")

class InputTamperedException(
    stepId: String,
) : RuntimeException("Input of step '$stepId' is not what the step showed")

class ConditionEvaluationException(
    reason: String,
) : RuntimeException("A flow condition could not be evaluated: $reason")

class PermanentIntegrationFailureException(
    reason: String,
) : IntegrationUnavailableException(reason)

class OnboardingFailedException(
    cause: Throwable? = null,
) : RuntimeException("The onboarding has failed and cannot continue: ${cause?.message}", cause)

class IntegrationCallFailedException(
    reason: String,
) : IntegrationUnavailableException(reason)

class ChallengeNotFoundException(
    challengeId: UUID,
) : RuntimeException("Challenge '$challengeId' is not pending")

class ChallengeFailedException(
    reason: String,
) : RuntimeException("Challenge failed: $reason")

class StepTypeNotSupportedException(
    stepType: String,
) : RuntimeException("Step type '$stepType' cannot be submitted yet")
