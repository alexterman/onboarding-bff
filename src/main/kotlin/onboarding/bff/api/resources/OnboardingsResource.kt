package onboarding.bff.api.resources

import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.module.kotlin.convertValue
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.annotation.Counted
import io.micrometer.core.annotation.Timed
import jakarta.ws.rs.core.Response
import onboarding.bff.api.generated.OnboardingsApi
import onboarding.bff.api.generated.model.CompleteOnboardingStep
import onboarding.bff.api.generated.model.ErrorResponse
import onboarding.bff.api.generated.model.ErrorResponseError
import onboarding.bff.api.generated.model.InputStep
import onboarding.bff.api.generated.model.NextStepRequest
import onboarding.bff.api.generated.model.OnboardingResponse
import onboarding.bff.api.generated.model.RejectOnboardingStep
import onboarding.bff.api.generated.model.Session
import onboarding.bff.api.generated.model.StartOnboardingRequest
import onboarding.bff.api.generated.model.SubmitStepRequest
import onboarding.bff.api.withCommonContext
import onboarding.bff.flow.OnboardingService
import onboarding.bff.flow.OnboardingProgress
import onboarding.bff.flow.StepDefinition

private val logger = KotlinLogging.logger {}
private val mapper = jacksonObjectMapper()

class OnboardingsResource(
    private val onboardingService: OnboardingService,
) : OnboardingsApi {
    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    @Counted
    override suspend fun startOnboarding(startOnboardingRequest: StartOnboardingRequest): Response =
        withCommonContext {
            logger.debug { "Request start onboarding [type: ${startOnboardingRequest.type}]" }
            val progress = onboardingService.startOnboarding(startOnboardingRequest.type)
            logger.debug { "Completed start onboarding [onboardingId: ${progress.onboardingId}, type: ${startOnboardingRequest.type}, next: ${progress.nextStep.id} (${progress.nextStep.type})]" }
            respondWith(progress)
        }

    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    @Counted
    override suspend fun getNextStep(nextStepRequest: NextStepRequest): Response =
        withCommonContext {
            logger.debug { "Request next step" }
            val progress = onboardingService.resumeOnboarding(nextStepRequest.session.jwt)
            logger.debug { "Completed next step [onboardingId: ${progress.onboardingId}, next: ${progress.nextStep.id} (${progress.nextStep.type})]" }
            respondWith(progress)
        }

    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    @Counted
    override suspend fun submitStep(submitStepRequest: SubmitStepRequest): Response =
        withCommonContext {
            logger.debug { "Request submit step [stepId: ${submitStepRequest.stepId}]" }
            val response = notImplemented()
            logger.debug { "Completed submit step [stepId: ${submitStepRequest.stepId}, status: ${response.status}]" }
            response
        }

    private fun respondWith(progress: OnboardingProgress): Response {
        val nextStep = progress.nextStep
        val response =
            when (nextStep.type) {
                "USER_INPUT", "CHALLENGE" -> InputStep(nextStep.id, InputStep.Type.valueOf(nextStep.type), nextStep.schemaAsMap())
                "COMPLETE_ONBOARDING" -> CompleteOnboardingStep(nextStep.id, CompleteOnboardingStep.Type.COMPLETE_ONBOARDING, nextStep.payloadAsMap())
                "REJECT_ONBOARDING" -> RejectOnboardingStep(nextStep.id, RejectOnboardingStep.Type.REJECT_ONBOARDING, nextStep.payloadAsMap())
                else -> error("Step '${nextStep.id}' of type ${nextStep.type} must not be shown to the user")
            }
        return Response.ok(OnboardingResponse(Session(progress.sessionJwt), response)).build()
    }

    private fun StepDefinition.schemaAsMap(): Map<String, Any> = mapper.convertValue(schema ?: JsonNodeFactory.instance.objectNode())

    private fun StepDefinition.payloadAsMap(): Map<String, Any> = mapper.convertValue(payload ?: JsonNodeFactory.instance.objectNode())

    private fun notImplemented(): Response =
        Response
            .status(Response.Status.NOT_IMPLEMENTED)
            .entity(ErrorResponse(ErrorResponseError("NOT_IMPLEMENTED", "Not implemented yet.")))
            .build()
}
