package onboarding.bff.core.onboarding

import com.fasterxml.jackson.databind.node.ObjectNode
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance
import onboarding.bff.core.challenges.ChallengeAction
import onboarding.bff.core.challenges.ChallengeProviders
import onboarding.bff.core.challenges.ChallengeResult
import onboarding.bff.core.challenges.ChallengeStatus
import onboarding.bff.core.challenges.PendingStepChallenge
import onboarding.bff.core.challenges.StepChallenge
import onboarding.bff.core.exceptions.ChallengeFailedException
import onboarding.bff.core.exceptions.ChallengeNotFoundException
import onboarding.bff.core.exceptions.OnboardingEndedException
import onboarding.bff.core.exceptions.OnboardingNotFoundException
import onboarding.bff.core.exceptions.StepNotAllowedException
import onboarding.bff.core.exceptions.StepTypeNotSupportedException
import onboarding.bff.core.flow.COMPLETE_ONBOARDING
import onboarding.bff.core.flow.Challenge
import onboarding.bff.core.flow.ChallengeOption
import onboarding.bff.core.flow.Flow
import onboarding.bff.core.flow.FlowRegistry
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.core.integrations.IntegrationContext
import onboarding.bff.core.integrations.IntegrationExecutor
import onboarding.bff.core.steps.StepHandler
import onboarding.bff.persistence.Onboarding
import onboarding.bff.persistence.OnboardingRepository
import onboarding.bff.persistence.StepSubmission
import onboarding.bff.security.FirstStepState
import onboarding.bff.security.OnboardingSession
import onboarding.bff.security.SessionConfig
import onboarding.bff.security.SessionJwtCodec
import java.time.Instant
import java.util.UUID

private val logger = KotlinLogging.logger {}

data class OnboardingNextStep(
    val onboardingId: UUID,
    val sessionJwt: String,
    val nextStep: StepDefinition,
    val challenge: StepChallenge? = null,
)

@ApplicationScoped
class OnboardingService(
    private val flowRegistry: FlowRegistry,
    private val onboardingRepository: OnboardingRepository,
    private val sessionJwtCodec: SessionJwtCodec,
    private val sessionConfig: SessionConfig,
    private val stepHandlers: Instance<StepHandler>,
    private val challengeProviders: ChallengeProviders,
    private val integrationExecutor: IntegrationExecutor,
) {
    fun startOnboarding(
        onboardingId: UUID,
        flowType: String,
    ): OnboardingNextStep {
        logger.debug { "startOnboarding [flowType: $flowType]" }
        val flow = flowRegistry.getNewestFlow(flowType)
        val expiresAt = Instant.now().plus(sessionConfig.startLifetime())
        val session = OnboardingSession(onboardingId, expiresAt, FirstStepState(flow.type, flow.version))

        logger.debug { "startOnboarding returns [stepId: ${flow.entryStep.id}]" }
        return OnboardingNextStep(onboardingId, sessionJwtCodec.issue(session), flow.entryStep)
    }

    fun resumeOnboarding(session: OnboardingSession): OnboardingNextStep {
        logger.debug { "resumeOnboarding" }
        val onboarding = onboardingRepository.findById(session.onboardingId)
        val firstStepState = session.firstStepState

        return when {
            onboarding != null -> toCurrentNextStep(onboarding)
            firstStepState != null -> toFirstStep(session, firstStepState)
            else -> throw OnboardingNotFoundException()
        }
    }

    fun submitStep(
        session: OnboardingSession,
        submittedStepId: String,
        userInput: ObjectNode,
    ): OnboardingNextStep {
        logger.debug {
            "submitStep [stepId: $submittedStepId, inputFields: ${userInput.fieldNames().asSequence().toList()}]"
        }
        val onboarding = onboardingRepository.findById(session.onboardingId)
        val firstStepState = session.firstStepState

        return when {
            onboarding != null -> submitLaterStep(onboarding, submittedStepId, userInput)
            firstStepState != null -> submitFirstStep(session, firstStepState, submittedStepId, userInput)
            else -> throw OnboardingNotFoundException()
        }
    }

    private fun submitLaterStep(
        onboarding: Onboarding,
        submittedStepId: String,
        userInput: ObjectNode,
    ): OnboardingNextStep {
        checkOnboardingIsInProgress(onboarding)

        val flow = flowRegistry.getFlow(onboarding.flowType, onboarding.flowVersion)
        val nextStep = flow.submit(submittedStepId, onboardingRepository.completedStepHistory(onboarding.onboardingId))

        val submittedStep = flow.step(submittedStepId)
        val submission = handleStep(submittedStep, userInput)

        if (submittedStep.challenge != null) {
            return requestStepChallenge(onboarding, submittedStep, submittedStep.challenge, submission)
        }

        val onboardingStatus = nextStep.onboardingStatus
        onboardingRepository.saveCompletedStep(onboarding.onboardingId, submission, onboardingStatus)

        logger.debug { "submitStep returns [nextStep: ${nextStep.id}, onboardingStatus: $onboardingStatus]" }
        return toOnboardingNextStep(onboarding, nextStep)
    }

    private fun submitFirstStep(
        session: OnboardingSession,
        firstStepState: FirstStepState,
        submittedStepId: String,
        userInput: ObjectNode,
    ): OnboardingNextStep {
        val flow = flowRegistry.getFlow(firstStepState.flowType, firstStepState.flowVersion)
        val firstStep = flow.entryStep
        val nextStep = flow.submitFirst(submittedStepId)

        val submission = handleStep(firstStep, userInput)
        val challenge = firstStep.challenge

        return if (challenge == null) {
            createOnboarding(session.onboardingId, flow, submission, nextStep)
        } else {
            requestFirstStepChallenge(session, firstStepState, firstStep, challenge, submission.input)
        }
    }

    fun initiateChallenge(
        session: OnboardingSession,
        challengeId: UUID,
        challengeType: String,
    ): OnboardingNextStep {
        logger.debug { "initiateChallenge [challengeId: $challengeId, challengeType: $challengeType]" }
        val isPassed = onboardingRepository.isChallengePassed(session.onboardingId, challengeId)
        val firstStepState = session.firstStepState?.takeIf { it.challengeId == challengeId }

        return when {
            isPassed -> toCurrentNextStep(findOnboarding(session.onboardingId))
            firstStepState == null -> initiateStepChallenge(session.onboardingId, challengeId, challengeType)
            else -> initiateFirstStepChallenge(session, firstStepState, challengeId, challengeType)
        }
    }

    fun confirmChallenge(
        session: OnboardingSession,
        challengeId: UUID,
        proof: ObjectNode,
    ): OnboardingNextStep {
        logger.debug { "confirmChallenge [challengeId: $challengeId]" }
        val isPassed = onboardingRepository.isChallengePassed(session.onboardingId, challengeId)
        val firstStepState = session.firstStepState?.takeIf { it.challengeId == challengeId }

        return when {
            isPassed -> toCurrentNextStep(findOnboarding(session.onboardingId))
            firstStepState == null -> confirmStepChallenge(session.onboardingId, challengeId, proof)
            else -> confirmFirstStepChallenge(session.onboardingId, firstStepState, challengeId, proof)
        }
    }

    private fun initiateStepChallenge(
        onboardingId: UUID,
        challengeId: UUID,
        challengeType: String,
    ): OnboardingNextStep {
        val pending = findPendingStepChallenge(onboardingId, challengeId)
        val challenge = toInitiatedChallenge(pending.step, pending.option, challengeId, challengeType)

        logger.debug { "initiateStepChallenge returns [stepId: ${pending.step.id}, next: ${challenge.next}]" }
        return toOnboardingNextStep(pending.onboarding, pending.step, challenge)
    }

    private fun confirmStepChallenge(
        onboardingId: UUID,
        challengeId: UUID,
        proof: ObjectNode,
    ): OnboardingNextStep {
        val pending = findPendingStepChallenge(onboardingId, challengeId)
        val result = verifyProof(pending.option, challengeId, proof)

        val nextStep = pending.flow.submit(pending.step.id, onboardingRepository.completedStepHistory(onboardingId))

        val onboardingStatus = nextStep.onboardingStatus
        onboardingRepository.completePendingStep(onboardingId, challengeId, result.details, onboardingStatus)

        logger.debug { "confirmStepChallenge returns [nextStep: ${nextStep.id}, onboardingStatus: $onboardingStatus]" }
        return toOnboardingNextStep(pending.onboarding, nextStep)
    }

    private fun requestFirstStepChallenge(
        session: OnboardingSession,
        firstStepState: FirstStepState,
        firstStep: StepDefinition,
        challenge: Challenge,
        input: ObjectNode,
    ): OnboardingNextStep {
        val challengeId = UUID.randomUUID()
        val waitingState = firstStepState.waitingFor(challengeId, input)
        val waitingSession = session.copy(firstStepState = waitingState)

        val stepChallenge = StepChallenge(challengeId, ChallengeAction.INITIATE, challenge.types)

        logger.debug { "submitStep returns [stepId: ${firstStep.id}, next: ${stepChallenge.next}]" }
        return OnboardingNextStep(session.onboardingId, sessionJwtCodec.issue(waitingSession), firstStep, stepChallenge)
    }

    private fun initiateFirstStepChallenge(
        session: OnboardingSession,
        firstStepState: FirstStepState,
        challengeId: UUID,
        challengeType: String,
    ): OnboardingNextStep {
        checkOnboardingDoesNotExist(session.onboardingId, challengeId)
        val flow = flowRegistry.getFlow(firstStepState.flowType, firstStepState.flowVersion)
        val option = flow.entryStep.challengeOption
        val challenge = toInitiatedChallenge(flow.entryStep, option, challengeId, challengeType)

        logger.debug { "initiateChallenge returns [stepId: ${flow.entryStep.id}, next: ${challenge.next}]" }
        return OnboardingNextStep(session.onboardingId, sessionJwtCodec.issue(session), flow.entryStep, challenge)
    }

    private fun confirmFirstStepChallenge(
        onboardingId: UUID,
        firstStepState: FirstStepState,
        challengeId: UUID,
        proof: ObjectNode,
    ): OnboardingNextStep {
        checkOnboardingDoesNotExist(onboardingId, challengeId)
        val flow = flowRegistry.getFlow(firstStepState.flowType, firstStepState.flowVersion)
        val option = flow.entryStep.challengeOption
        val result = verifyProof(option, challengeId, proof)

        val submission =
            StepSubmission.completed(flow.entryStep.id, checkNotNull(firstStepState.input), result.details, challengeId)

        return createOnboarding(onboardingId, flow, submission, flow.submitFirst(flow.entryStep.id))
    }

    private fun createOnboarding(
        onboardingId: UUID,
        flow: Flow,
        firstStepSubmission: StepSubmission,
        nextStep: StepDefinition,
    ): OnboardingNextStep {
        val expiresAt = Instant.now().plus(sessionConfig.lifetime())
        onboardingRepository.create(
            onboardingId,
            flow.type,
            flow.version,
            expiresAt,
            firstStepSubmission,
            nextStep.onboardingStatus,
        )

        val sessionJwt = sessionJwtCodec.issue(OnboardingSession(onboardingId, expiresAt))
        val context = IntegrationContext(onboardingId, flow.type, flow.version)
        logger.debug { "createOnboarding returns [nextStep: ${nextStep.id}]" }

        return OnboardingNextStep(onboardingId, sessionJwt, integrationExecutor.invoke(nextStep, context))
    }

    private fun toFirstStep(
        session: OnboardingSession,
        firstStepState: FirstStepState,
    ): OnboardingNextStep {
        val flow = flowRegistry.getFlow(firstStepState.flowType, firstStepState.flowVersion)

        return OnboardingNextStep(session.onboardingId, sessionJwtCodec.issue(session), flow.entryStep)
    }

    private fun toCurrentNextStep(onboarding: Onboarding): OnboardingNextStep {
        val flow = flowRegistry.getFlow(onboarding.flowType, onboarding.flowVersion)
        val nextStep = flow.nextStep(onboardingRepository.completedStepHistory(onboarding.onboardingId))

        logger.debug { "toCurrentNextStep returns [nextStep: ${nextStep.id}]" }
        return toOnboardingNextStep(onboarding, nextStep)
    }

    private fun toInitiatedChallenge(
        step: StepDefinition,
        option: ChallengeOption,
        challengeId: UUID,
        challengeType: String,
    ): StepChallenge {
        if (!option.accepts(challengeType)) {
            throw ChallengeFailedException("type '$challengeType' is not an option of step '${step.id}'")
        }
        val data = challengeProviders.get(option.provider).initiate(challengeId)

        return StepChallenge(challengeId, ChallengeAction.CONFIRM, data = data)
    }

    private fun verifyProof(
        option: ChallengeOption,
        challengeId: UUID,
        proof: ObjectNode,
    ): ChallengeResult {
        val result = challengeProviders.get(option.provider).confirm(challengeId, proof)
        if (result.status != ChallengeStatus.PASSED) {
            throw ChallengeFailedException("provider answered ${result.status}")
        }

        return result
    }

    private fun requestStepChallenge(
        onboarding: Onboarding,
        step: StepDefinition,
        challenge: Challenge,
        submission: StepSubmission,
    ): OnboardingNextStep {
        val challengeId = UUID.randomUUID()
        val pendingSubmission = submission.pending(challengeId)
        onboardingRepository.savePendingStep(onboarding.onboardingId, pendingSubmission)

        val stepChallenge = StepChallenge(challengeId, ChallengeAction.INITIATE, challenge.types)

        logger.debug { "submitStep returns [stepId: ${step.id}, next: ${stepChallenge.next}]" }
        return toOnboardingNextStep(onboarding, step, stepChallenge)
    }

    private fun findPendingStepChallenge(
        onboardingId: UUID,
        challengeId: UUID,
    ): PendingStepChallenge {
        val onboarding = findOnboarding(onboardingId)
        checkOnboardingIsInProgress(onboarding)

        val stepId =
            onboardingRepository.findPendingStepId(onboardingId, challengeId)
                ?: throw ChallengeNotFoundException(challengeId)

        val flow = flowRegistry.getFlow(onboarding.flowType, onboarding.flowVersion)
        val step = flow.step(stepId)
        val option = step.challengeOption

        return PendingStepChallenge(onboarding, flow, step, option)
    }

    private fun checkOnboardingDoesNotExist(
        onboardingId: UUID,
        challengeId: UUID,
    ) {
        if (onboardingRepository.findById(onboardingId) != null) throw ChallengeNotFoundException(challengeId)
    }

    private fun checkOnboardingIsInProgress(onboarding: Onboarding) {
        if (onboarding.status != OnboardingStatus.IN_PROGRESS) throw OnboardingEndedException()
    }

    private fun handleStep(
        step: StepDefinition,
        userInput: ObjectNode,
    ): StepSubmission {
        val stepHandler =
            stepHandlers.firstOrNull { it.stepType == step.type }
                ?: throw StepTypeNotSupportedException(step.type)
        return stepHandler.handle(step, userInput)
    }

    private fun findOnboarding(onboardingId: UUID): Onboarding =
        onboardingRepository.findById(onboardingId) ?: throw OnboardingNotFoundException()

    private fun toOnboardingNextStep(
        onboarding: Onboarding,
        nextStep: StepDefinition,
        challenge: StepChallenge? = null,
    ): OnboardingNextStep {
        val context = IntegrationContext(onboarding.onboardingId, onboarding.flowType, onboarding.flowVersion)

        return OnboardingNextStep(
            onboarding.onboardingId,
            sessionJwtCodec.issue(OnboardingSession(onboarding.onboardingId, onboarding.expiresAt)),
            integrationExecutor.invoke(nextStep, context),
            challenge,
        )
    }
}
