package onboarding.bff.api.exceptions

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.exc.MismatchedInputException
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.validation.ConstraintViolationException
import jakarta.ws.rs.WebApplicationException
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import onboarding.bff.api.generated.model.ErrorResponse
import onboarding.bff.api.generated.model.ErrorResponseError
import onboarding.bff.core.exceptions.ChallengeFailedException
import onboarding.bff.core.exceptions.ChallengeNotFoundException
import onboarding.bff.core.exceptions.InputTamperedException
import onboarding.bff.core.exceptions.InputTooLargeException
import onboarding.bff.core.exceptions.IntegrationUnavailableException
import onboarding.bff.core.exceptions.InvalidInputException
import onboarding.bff.core.exceptions.InvalidSessionException
import onboarding.bff.core.exceptions.OnboardingEndedException
import onboarding.bff.core.exceptions.OnboardingFailedException
import onboarding.bff.core.exceptions.OnboardingNotFoundException
import onboarding.bff.core.exceptions.StepNotAllowedException
import onboarding.bff.core.exceptions.StepTypeNotSupportedException
import onboarding.bff.core.exceptions.UnknownFlowTypeException
import org.eclipse.microprofile.faulttolerance.exceptions.FaultToleranceException
import org.jboss.resteasy.reactive.server.ServerExceptionMapper

private val logger = KotlinLogging.logger {}

private const val INVALID_REQUEST = "INVALID_REQUEST"

/** Converts validation and malformed-body failures into the separate error envelope (never a `step` or `action`). */
class ExceptionMappers {
    @ServerExceptionMapper
    fun mapConstraintViolation(exception: ConstraintViolationException): Response {
        logger.debug { "Request validation failed: ${exception.constraintViolations.map { it.propertyPath }}" }
        return invalidRequest()
    }

    /** Missing or wrongly typed fields (generated models have non-null required properties). */
    @ServerExceptionMapper
    fun mapMismatchedInput(exception: MismatchedInputException): Response {
        logger.debug { "Mismatched request body: ${exception.originalMessage}" }
        return invalidRequest()
    }

    @ServerExceptionMapper
    fun mapMalformedBody(exception: JsonProcessingException): Response {
        logger.debug { "Malformed request body: ${exception.originalMessage}" }
        return invalidRequest()
    }

    /**
     * Quarkus REST wraps unparsable bodies in a 400 WebApplicationException; other statuses (404, 415, ...) pass
     * through.
     */
    @ServerExceptionMapper
    fun mapWebApplicationException(exception: WebApplicationException): Response {
        if (exception.response.status != Response.Status.BAD_REQUEST.statusCode) {
            return exception.response
        }
        logger.debug { "Bad request: ${exception.message}" }
        return invalidRequest()
    }

    @ServerExceptionMapper
    fun mapInputTooLarge(exception: InputTooLargeException): Response {
        logger.debug { exception.message }
        return invalidRequest()
    }

    @ServerExceptionMapper
    fun mapUnknownFlowType(exception: UnknownFlowTypeException): Response {
        logger.debug { exception.message }
        return errorResponse(Response.Status.BAD_REQUEST, "UNKNOWN_FLOW_TYPE", "The flow type is not available.")
    }

    @ServerExceptionMapper
    fun mapInvalidSession(exception: InvalidSessionException): Response {
        logger.debug { exception.message }
        return errorResponse(Response.Status.UNAUTHORIZED, "INVALID_SESSION", "The session is not valid.")
    }

    @ServerExceptionMapper
    fun mapOnboardingNotFound(exception: OnboardingNotFoundException): Response {
        logger.debug { exception.message }
        return errorResponse(Response.Status.NOT_FOUND, "ONBOARDING_NOT_FOUND", "The onboarding was not found.")
    }

    @ServerExceptionMapper
    fun mapStepNotAllowed(exception: StepNotAllowedException): Response {
        logger.debug { exception.message }
        return stepNotAllowed()
    }

    @ServerExceptionMapper
    fun mapOnboardingFailed(exception: OnboardingFailedException): Response {
        logger.error { exception.message }
        return errorResponse(
            Response.Status.CONFLICT,
            "ONBOARDING_FAILED",
            "The onboarding has failed and cannot continue.",
        )
    }

    @ServerExceptionMapper
    fun mapInputTampered(exception: InputTamperedException): Response {
        logger.warn { exception.message }
        return errorResponse(Response.Status.FORBIDDEN, "INPUT_TAMPERED", "The input is not what the step sent.")
    }

    @ServerExceptionMapper
    fun mapOnboardingEnded(exception: OnboardingEndedException): Response {
        logger.debug { exception.message }
        return stepNotAllowed()
    }

    @ServerExceptionMapper
    fun mapInvalidInput(exception: InvalidInputException): Response {
        logger.debug { exception.message }
        return errorResponse(Response.Status.BAD_REQUEST, "INVALID_INPUT", "The input is not valid.")
    }

    @ServerExceptionMapper
    fun mapChallengeNotFound(exception: ChallengeNotFoundException): Response {
        logger.debug { exception.message }
        return errorResponse(Response.Status.NOT_FOUND, "CHALLENGE_NOT_FOUND", "The challenge is not active.")
    }

    @ServerExceptionMapper
    fun mapChallengeFailed(exception: ChallengeFailedException): Response {
        logger.debug { exception.message }
        return errorResponse(Response.Status.BAD_REQUEST, "CHALLENGE_FAILED", "The challenge was not passed.")
    }

    @ServerExceptionMapper
    fun mapIntegrationUnavailable(exception: IntegrationUnavailableException): Response =
        toIntegrationUnavailable(exception)

    @ServerExceptionMapper
    fun mapIntegrationRefused(exception: FaultToleranceException): Response = toIntegrationUnavailable(exception)

    private fun toIntegrationUnavailable(exception: Exception): Response {
        logger.error { exception.message }
        return errorResponse(
            Response.Status.INTERNAL_SERVER_ERROR,
            "INTEGRATION_UNAVAILABLE",
            "The step could not be completed. Try again.",
        )
    }

    @ServerExceptionMapper
    fun mapStepTypeNotSupported(exception: StepTypeNotSupportedException): Response {
        logger.debug { exception.message }
        return notImplemented()
    }

    private fun invalidRequest(): Response =
        errorResponse(Response.Status.BAD_REQUEST, INVALID_REQUEST, "The request is invalid.")

    private fun notImplemented(): Response =
        errorResponse(Response.Status.NOT_IMPLEMENTED, "NOT_IMPLEMENTED", "This step cannot be submitted yet.")

    private fun stepNotAllowed(): Response =
        errorResponse(Response.Status.CONFLICT, "STEP_NOT_ALLOWED", "The step cannot be submitted now.")

    private fun errorResponse(
        status: Response.Status,
        code: String,
        message: String,
    ): Response {
        val errorResponse = ErrorResponse(ErrorResponseError(code, message))
        logger.debug { "Response ${status.statusCode} $errorResponse" }

        return Response
            .status(status)
            .type(MediaType.APPLICATION_JSON)
            .entity(errorResponse)
            .build()
    }
}
