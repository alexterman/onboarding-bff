package onboarding.bff.api.resources

import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.convertValue
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.annotation.Timed
import io.smallrye.common.annotation.RunOnVirtualThread
import jakarta.ws.rs.core.Response
import onboarding.bff.api.generated.OnboardingsApi
import onboarding.bff.api.generated.model.Action
import onboarding.bff.api.generated.model.ConfirmChallengeRequest
import onboarding.bff.api.generated.model.InitiateChallengeRequest
import onboarding.bff.api.generated.model.NextStepRequest
import onboarding.bff.api.generated.model.OnboardingResponse
import onboarding.bff.api.generated.model.Session
import onboarding.bff.api.generated.model.StartOnboardingRequest
import onboarding.bff.api.generated.model.Step
import onboarding.bff.api.generated.model.SubmitStepRequest
import onboarding.bff.core.challenges.StepChallenge
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.core.onboarding.OnboardingNextStep
import onboarding.bff.core.onboarding.OnboardingService
import onboarding.bff.security.OnboardingSession
import onboarding.bff.security.SessionJwtCodec
import org.jboss.logging.MDC
import java.util.UUID

private val logger = KotlinLogging.logger {}
private val mapper = jacksonObjectMapper()
private val PRESENTED_STEP_TYPES = setOf("USER_INPUT", "COMPLETE_ONBOARDING", "REJECT_ONBOARDING")

@RunOnVirtualThread
class OnboardingsResource(
    private val onboardingService: OnboardingService,
    private val sessionJwtCodec: SessionJwtCodec,
) : OnboardingsApi {
    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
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
    override fun getNextStep(nextStepRequest: NextStepRequest): Response {
        val session = readSession(nextStepRequest.session.jwt)
        logger.debug { "Request next step $nextStepRequest" }
        val onboardingNextStep = onboardingService.resumeOnboarding(session)
        val onboardingResponse = toOnboardingResponse(onboardingNextStep)
        logger.debug { "Response next step $onboardingResponse" }

        return Response.ok(onboardingResponse).build()
    }

    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    override fun submitStep(submitStepRequest: SubmitStepRequest): Response {
        val session = readSession(submitStepRequest.session.jwt)
        logger.debug { "Request submit step $submitStepRequest" }
        val onboardingNextStep =
            onboardingService.submitStep(
                session,
                submitStepRequest.stepId,
                mapper.valueToTree(submitStepRequest.userInput),
            )
        val onboardingResponse = toOnboardingResponse(onboardingNextStep)
        logger.debug { "Response submit step $onboardingResponse" }

        return Response.ok(onboardingResponse).build()
    }

    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    override fun initiateChallenge(initiateChallengeRequest: InitiateChallengeRequest): Response {
        val session = readSession(initiateChallengeRequest.session.jwt)
        logger.debug { "Request initiate challenge $initiateChallengeRequest" }
        val onboardingNextStep =
            onboardingService.initiateChallenge(
                session,
                initiateChallengeRequest.challengeId,
                initiateChallengeRequest.challengeType,
            )
        val onboardingResponse = toOnboardingResponse(onboardingNextStep)
        logger.debug { "Response initiate challenge $onboardingResponse" }

        return Response.ok(onboardingResponse).build()
    }

    @Timed(percentiles = [0.50, 0.75, 0.95, 0.99], histogram = true)
    override fun confirmChallenge(confirmChallengeRequest: ConfirmChallengeRequest): Response {
        val session = readSession(confirmChallengeRequest.session.jwt)
        logger.debug { "Request confirm challenge $confirmChallengeRequest" }
        val onboardingNextStep =
            onboardingService.confirmChallenge(
                session,
                confirmChallengeRequest.challengeId,
                mapper.valueToTree(confirmChallengeRequest.data),
            )
        val onboardingResponse = toOnboardingResponse(onboardingNextStep)
        logger.debug { "Response confirm challenge $onboardingResponse" }

        return Response.ok(onboardingResponse).build()
    }

    private fun readSession(sessionJwt: String): OnboardingSession {
        val session = sessionJwtCodec.read(sessionJwt)
        addToLogContext(session.onboardingId)

        return session
    }

    private fun addToLogContext(onboardingId: UUID) {
        MDC.put("onboardingId", onboardingId.toString())
    }

    private fun toOnboardingResponse(onboardingNextStep: OnboardingNextStep): OnboardingResponse {
        val step = onboardingNextStep.nextStep
        val action = toAction(step, onboardingNextStep.challenge)

        return OnboardingResponse(
            Session(onboardingNextStep.sessionJwt),
            toStep(step, action.type == Action.Type.SUBMIT_INPUT),
            action,
        )
    }

    private fun buildStepPayload(
        step: StepDefinition,
        isInputAction: Boolean,
    ): ObjectNode? {
        val inputPayload = step.inputPayload?.takeIf { isInputAction } ?: return step.payload

        return inputPayload.deepCopy().apply { step.payload?.let { setAll<ObjectNode>(it) } }
    }

    private fun toStep(
        step: StepDefinition,
        isInputAction: Boolean,
    ): Step {
        if (step.type !in
            PRESENTED_STEP_TYPES
        ) {
            error("Step '${step.id}' of type ${step.type} must not be sent to the app")
        }

        return Step(
            step.id,
            Step.Type.valueOf(step.type),
            buildStepPayload(step, isInputAction)?.let { mapper.convertValue<Map<String, Any>>(it) },
        )
    }

    private fun toAction(
        step: StepDefinition,
        challenge: StepChallenge?,
    ): Action =
        when {
            challenge != null -> {
                Action(
                    type = Action.Type.valueOf(challenge.next.name),
                    schema = challenge.schema?.let { mapper.convertValue<Map<String, Any>>(it) },
                    challengeId = challenge.challengeId,
                    challengeTypes = challenge.challengeTypes,
                    data = challenge.data?.let { mapper.convertValue<Map<String, Any>>(it) },
                )
            }

            step.isTerminal -> {
                Action(Action.Type.NONE)
            }

            else -> {
                Action(
                    type = Action.Type.SUBMIT_INPUT,
                    schema = step.schema?.let { mapper.convertValue<Map<String, Any>>(it) },
                )
            }
        }
}
