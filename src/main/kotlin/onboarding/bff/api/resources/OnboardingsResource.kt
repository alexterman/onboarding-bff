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
import onboarding.bff.api.generated.model.ChallengeStep
import onboarding.bff.api.generated.model.CompleteOnboardingStep
import onboarding.bff.api.generated.model.ConfirmChallengeRequest
import onboarding.bff.api.generated.model.InitiateChallengeRequest
import onboarding.bff.api.generated.model.InputStep
import onboarding.bff.api.generated.model.NextStepRequest
import onboarding.bff.api.generated.model.OnboardingResponse
import onboarding.bff.api.generated.model.RejectOnboardingStep
import onboarding.bff.api.generated.model.Session
import onboarding.bff.api.generated.model.StartOnboardingRequest
import onboarding.bff.api.generated.model.SubmitStepRequest
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.core.onboarding.OnboardingNextStep
import onboarding.bff.core.onboarding.OnboardingService
import onboarding.bff.core.onboarding.StepChallenge
import onboarding.bff.security.SessionJwtCodec
import org.jboss.logging.MDC
import java.util.UUID

private val logger = KotlinLogging.logger {}
private val mapper = jacksonObjectMapper()

@RunOnVirtualThread
class OnboardingsResource(
    private val onboardingService: OnboardingService,
    private val sessionJwtCodec: SessionJwtCodec,
) : OnboardingsApi {
    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    @Counted
    override fun startOnboarding(startOnboardingRequest: StartOnboardingRequest): Response {
        val onboardingId = UUID.randomUUID()
        addToLogContext(onboardingId)
        logger.debug { "Request start onboarding [type: $startOnboardingRequest]" }
        val onboardingNextStep = onboardingService.startOnboarding(onboardingId, startOnboardingRequest.type)
        val onboardingResponse = toOnboardingResponse(onboardingNextStep)
        logger.debug { "Response start onboarding $onboardingResponse" }

        return Response.ok(onboardingResponse).build()
    }

    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    @Counted
    override fun getNextStep(nextStepRequest: NextStepRequest): Response {
        val onboardingId = onboardingIdFromSession(nextStepRequest.session.jwt)
        logger.debug { "Request next step $nextStepRequest" }
        val onboardingNextStep = onboardingService.resumeOnboarding(onboardingId)
        val onboardingResponse = toOnboardingResponse(onboardingNextStep)
        logger.debug { "Response next step $onboardingResponse" }

        return Response.ok(onboardingResponse).build()
    }

    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    @Counted
    override fun submitStep(submitStepRequest: SubmitStepRequest): Response {
        val onboardingId = onboardingIdFromSession(submitStepRequest.session.jwt)
        logger.debug { "Request submit step $submitStepRequest" }
        val onboardingNextStep =
            onboardingService.submitStep(
                onboardingId,
                submitStepRequest.stepId,
                mapper.valueToTree(submitStepRequest.userInput),
            )
        val onboardingResponse = toOnboardingResponse(onboardingNextStep)
        logger.debug { "Response submit step $onboardingResponse" }

        return Response.ok(onboardingResponse).build()
    }

    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    @Counted
    override fun initiateChallenge(initiateChallengeRequest: InitiateChallengeRequest): Response {
        val onboardingId = onboardingIdFromSession(initiateChallengeRequest.session.jwt)
        logger.debug { "Request initiate challenge $initiateChallengeRequest" }
        val onboardingNextStep =
            onboardingService.initiateChallenge(
                onboardingId,
                initiateChallengeRequest.challengeId,
                initiateChallengeRequest.challengeType,
            )
        val onboardingResponse = toOnboardingResponse(onboardingNextStep)
        logger.debug { "Response initiate challenge $onboardingResponse" }

        return Response.ok(onboardingResponse).build()
    }

    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    @Counted
    override fun confirmChallenge(confirmChallengeRequest: ConfirmChallengeRequest): Response {
        val onboardingId = onboardingIdFromSession(confirmChallengeRequest.session.jwt)
        logger.debug { "Request confirm challenge $confirmChallengeRequest" }
        val onboardingNextStep =
            onboardingService.confirmChallenge(
                onboardingId,
                confirmChallengeRequest.challengeId,
                mapper.valueToTree(confirmChallengeRequest.data),
            )
        val onboardingResponse = toOnboardingResponse(onboardingNextStep)
        logger.debug { "Response confirm challenge $onboardingResponse" }

        return Response.ok(onboardingResponse).build()
    }

    private fun onboardingIdFromSession(sessionJwt: String): UUID {
        val onboardingId = sessionJwtCodec.onboardingIdFrom(sessionJwt)
        addToLogContext(onboardingId)
        return onboardingId
    }

    private fun addToLogContext(onboardingId: UUID) {
        MDC.put("onboardingId", onboardingId.toString())
    }

    private fun toOnboardingResponse(onboardingNextStep: OnboardingNextStep): OnboardingResponse {
        val challenge = onboardingNextStep.challenge
        val nextStep =
            if (challenge == null) {
                toResponseStep(onboardingNextStep.nextStep)
            } else {
                toChallengeStep(onboardingNextStep.nextStep, challenge)
            }

        return OnboardingResponse(Session(onboardingNextStep.sessionJwt), nextStep)
    }

    private fun toChallengeStep(
        step: StepDefinition,
        challenge: StepChallenge,
    ): ChallengeStep =
        ChallengeStep(
            id = step.id,
            type = ChallengeStep.Type.valueOf(step.type),
            next = ChallengeStep.Next.valueOf(challenge.next.name),
            challengeId = challenge.challengeId,
            challengeTypes = challenge.challengeTypes,
            data = challenge.data?.let { mapper.convertValue<Map<String, Any>>(it) },
        )

    private fun toResponseStep(nextStep: StepDefinition): Any =
        when (nextStep.type) {
            "USER_INPUT" -> {
                InputStep(
                    id = nextStep.id,
                    type = InputStep.Type.valueOf(nextStep.type),
                    schema = nextStep.schemaAsMap(),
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

    private fun StepDefinition.schemaAsMap(): Map<String, Any> =
        mapper.convertValue(schema ?: JsonNodeFactory.instance.objectNode())

    private fun StepDefinition.payloadAsMap(): Map<String, Any> =
        mapper.convertValue(payload ?: JsonNodeFactory.instance.objectNode())
}
