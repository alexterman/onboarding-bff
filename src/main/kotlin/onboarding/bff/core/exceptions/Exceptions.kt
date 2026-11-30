package onboarding.bff.core.exceptions

import java.util.UUID

class InvalidFlowException(
    val problems: List<String>,
) : RuntimeException("Invalid flow configuration:\n" + problems.joinToString("\n") { " - $it" })

class UnknownFlowTypeException(
    flowType: String,
) : RuntimeException("Unknown flow type '$flowType'")

class InvalidSessionException(
    cause: Throwable,
) : RuntimeException("Session is missing, invalid or expired", cause)

class OnboardingNotFoundException : RuntimeException("Onboarding not found")

class StepNotAllowedException(
    stepId: String,
) : RuntimeException("Step '$stepId' is not the next step")

class OnboardingEndedException : RuntimeException("Onboarding has already ended")

class InvalidInputException(
    stepId: String,
) : RuntimeException("Input for step '$stepId' does not match its schema")

class ChallengeNotSupportedException(
    stepId: String,
) : RuntimeException("Step '$stepId' has more than one challenge option, which cannot be run yet")

class ChallengeNotFoundException(
    challengeId: UUID,
) : RuntimeException("Challenge '$challengeId' is not pending")

class ChallengeFailedException(
    reason: String,
) : RuntimeException("Challenge failed: $reason")

class StepTypeNotSupportedException(
    stepType: String,
) : RuntimeException("Step type '$stepType' cannot be submitted yet")
