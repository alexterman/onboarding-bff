package onboarding.bff.core.exceptions

class InvalidFlowException(
    val problems: List<String>,
) : RuntimeException("Invalid flow configuration:\n" + problems.joinToString("\n") { " - $it" })

class UnknownFlowTypeException(
    flowType: String,
) : RuntimeException("Unknown flow type '$flowType'")

class InvalidSessionException : RuntimeException("Session is missing, invalid or expired")

class OnboardingNotFoundException : RuntimeException("Onboarding not found")

class StepNotAllowedException(
    stepId: String,
) : RuntimeException("Step '$stepId' is not the next step")

class OnboardingEndedException : RuntimeException("Onboarding has already ended")

class InvalidInputException(
    stepId: String,
) : RuntimeException("Input for step '$stepId' does not match its schema")

class ChallengeFailedException(
    stepId: String,
) : RuntimeException("Challenge of step '$stepId' failed")

class ChallengeUnavailableException(
    stepId: String,
) : RuntimeException("Challenge of step '$stepId' could not be verified")

class StepTypeNotSupportedException(
    stepType: String,
) : RuntimeException("Step type '$stepType' cannot be submitted yet")
