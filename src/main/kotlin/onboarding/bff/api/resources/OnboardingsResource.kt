package onboarding.bff.api.resources

import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.module.kotlin.convertValue
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.annotation.Counted
import io.micrometer.core.annotation.Timed
import io.smallrye.common.annotation.RunOnVirtualThread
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
import onboarding.bff.core.flow.CHALLENGE
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.core.onboarding.OnboardingNextStep
import onboarding.bff.core.onboarding.OnboardingService

private val logger = KotlinLogging.logger {}
private val mapper = jacksonObjectMapper()

@RunOnVirtualThread
class OnboardingsResource(
    private val onboardingService: OnboardingService,
) : OnboardingsApi {
    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    @Counted
    override fun startOnboarding(startOnboardingRequest: StartOnboardingRequest): Response {
        logger.debug { "Request start onboarding [type: ${startOnboardingRequest.type}]" }
        val onboardingNextStep = onboardingService.startOnboarding(startOnboardingRequest.type)
        logger.debug {
            "Completed start onboarding [onboardingId: ${onboardingNextStep.onboardingId}, type: ${startOnboardingRequest.type}, next: ${onboardingNextStep.nextStep.id} (${onboardingNextStep.nextStep.type})]"
        }
        return respondWith(onboardingNextStep)
    }

    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    @Counted
    override fun getNextStep(nextStepRequest: NextStepRequest): Response {
        logger.debug { "Request next step" }
        val onboardingNextStep = onboardingService.resumeOnboarding(nextStepRequest.session.jwt)
        logger.debug {
            "Completed next step [onboardingId: ${onboardingNextStep.onboardingId}, next: ${onboardingNextStep.nextStep.id} (${onboardingNextStep.nextStep.type})]"
        }
        return respondWith(onboardingNextStep)
    }

    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    @Counted
    override fun submitStep(submitStepRequest: SubmitStepRequest): Response {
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
        return respondWith(onboardingNextStep)
    }

    private fun respondWith(onboardingNextStep: OnboardingNextStep): Response {
        val nextStep = onboardingNextStep.nextStep
        val response =
            when (nextStep.type) {
                "USER_INPUT", "CHALLENGE" -> {
                    InputStep(
                        id = nextStep.id,
                        type = InputStep.Type.valueOf(nextStep.type),
                        schema = nextStep.schemaAsMap(),
                        challengeType = nextStep.challengeType.takeIf { nextStep.type == CHALLENGE },
                        provider = nextStep.provider.takeIf { nextStep.type == CHALLENGE },
                        config = nextStep.configAsMap().takeIf { nextStep.type == CHALLENGE },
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

    private fun StepDefinition.configAsMap(): Map<String, Any>? = config?.let { mapper.convertValue(it) }

    private fun StepDefinition.payloadAsMap(): Map<String, Any> =
        mapper.convertValue(payload ?: JsonNodeFactory.instance.objectNode())
}
