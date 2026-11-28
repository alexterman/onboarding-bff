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
import onboarding.bff.api.generated.model.InputStep
import onboarding.bff.api.generated.model.NextStepRequest
import onboarding.bff.api.generated.model.OnboardingResponse
import onboarding.bff.api.generated.model.RejectOnboardingStep
import onboarding.bff.api.generated.model.Session
import onboarding.bff.api.generated.model.StartOnboardingRequest
import onboarding.bff.api.generated.model.SubmitStepRequest
import onboarding.bff.api.withCommonContext
import onboarding.bff.flow.OnboardingNextStep
import onboarding.bff.flow.OnboardingService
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
            val onboardingNextStep = onboardingService.startOnboarding(startOnboardingRequest.type)
            logger.debug {
                "Completed start onboarding [onboardingId: ${onboardingNextStep.onboardingId}, type: ${startOnboardingRequest.type}, next: ${onboardingNextStep.nextStep.id} (${onboardingNextStep.nextStep.type})]"
            }
            respondWith(onboardingNextStep)
        }

    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    @Counted
    override suspend fun getNextStep(nextStepRequest: NextStepRequest): Response =
        withCommonContext {
            logger.debug { "Request next step" }
            val onboardingNextStep = onboardingService.resumeOnboarding(nextStepRequest.session.jwt)
            logger.debug {
                "Completed next step [onboardingId: ${onboardingNextStep.onboardingId}, next: ${onboardingNextStep.nextStep.id} (${onboardingNextStep.nextStep.type})]"
            }
            respondWith(onboardingNextStep)
        }

    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    @Counted
    override suspend fun submitStep(submitStepRequest: SubmitStepRequest): Response =
        withCommonContext {
            logger.debug { "Request submit step [stepId: ${submitStepRequest.stepId}]" }
            val onboardingNextStep =
                onboardingService.submitStep(
                    submitStepRequest.session.jwt,
                    submitStepRequest.stepId,
                    mapper.valueToTree(submitStepRequest.userInput),
                )
            logger.debug {
                "Completed submit step [onboardingId: ${onboardingNextStep.onboardingId}, " +
                    "stepId: ${submitStepRequest.stepId}, next: ${onboardingNextStep.nextStep.id} (${onboardingNextStep.nextStep.type})]"
            }
            respondWith(onboardingNextStep)
        }

    private fun respondWith(onboardingNextStep: OnboardingNextStep): Response {
        val nextStep = onboardingNextStep.nextStep
        val response =
            when (nextStep.type) {
                "USER_INPUT", "CHALLENGE" -> {
                    InputStep(
                        nextStep.id,
                        InputStep.Type.valueOf(nextStep.type),
                        nextStep.schemaAsMap(),
                    )
                }

                "COMPLETE_ONBOARDING" -> {
                    CompleteOnboardingStep(
                        nextStep.id,
                        CompleteOnboardingStep.Type.COMPLETE_ONBOARDING,
                        nextStep.payloadAsMap(),
                    )
                }

                "REJECT_ONBOARDING" -> {
                    RejectOnboardingStep(
                        nextStep.id,
                        RejectOnboardingStep.Type.REJECT_ONBOARDING,
                        nextStep.payloadAsMap(),
                    )
                }

                else -> {
                    error("Step '${nextStep.id}' of type ${nextStep.type} must not be shown to the user")
                }
            }
        return Response.ok(OnboardingResponse(Session(onboardingNextStep.sessionJwt), response)).build()
    }

    private fun StepDefinition.schemaAsMap(): Map<String, Any> =
        mapper.convertValue(schema ?: JsonNodeFactory.instance.objectNode())

    private fun StepDefinition.payloadAsMap(): Map<String, Any> =
        mapper.convertValue(payload ?: JsonNodeFactory.instance.objectNode())
}
