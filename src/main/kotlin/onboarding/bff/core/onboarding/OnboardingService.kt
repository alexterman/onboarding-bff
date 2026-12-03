package onboarding.bff.core.onboarding

import com.fasterxml.jackson.databind.node.ObjectNode
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance
import onboarding.bff.core.challenges.ChallengeProviders
import onboarding.bff.core.challenges.ChallengeResult
import onboarding.bff.core.challenges.ChallengeStatus
import onboarding.bff.core.exceptions.ChallengeFailedException
import onboarding.bff.core.exceptions.ChallengeNotFoundException
import onboarding.bff.core.exceptions.ChallengeNotSupportedException
import onboarding.bff.core.exceptions.InputTooLargeException
import onboarding.bff.core.exceptions.OnboardingEndedException
import onboarding.bff.core.exceptions.OnboardingNotFoundException
import onboarding.bff.core.exceptions.StepNotAllowedException
import onboarding.bff.core.exceptions.StepTypeNotSupportedException
import onboarding.bff.core.flow.COMPLETE_ONBOARDING
import onboarding.bff.core.flow.Challenge
import onboarding.bff.core.flow.ChallengeOption
import onboarding.bff.core.flow.Flow
import onboarding.bff.core.flow.FlowRegistry
import onboarding.bff.core.flow.FlowResolver
import onboarding.bff.core.flow.REJECT_ONBOARDING
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.core.flow.TERMINAL_STEP_TYPES
import onboarding.bff.core.integrations.IntegrationContext
import onboarding.bff.core.integrations.IntegrationExecutor
import onboarding.bff.core.steps.StepHandler
import onboarding.bff.persistence.Onboarding
import onboarding.bff.persistence.OnboardingRepository
import onboarding.bff.persistence.OnboardingStatus
import onboarding.bff.persistence.StepSubmission
import onboarding.bff.persistence.SubmissionStatus
import onboarding.bff.security.FirstStepState
import onboarding.bff.security.OnboardingSession
import onboarding.bff.security.SessionConfig
import onboarding.bff.security.SessionJwtCodec
import java.time.Instant
import java.util.UUID

private val logger = KotlinLogging.logger {}

private const val MAXIMUM_SESSION_INPUT_BYTES = 4096

data class OnboardingNextStep(
    val onboardingId: UUID,
    val sessionJwt: String,
    val nextStep: StepDefinition,
    val challenge: StepChallenge? = null,
)

enum class ChallengeAction {
    INITIATE,
    CONFIRM,
}

data class StepChallenge(
    val challengeId: UUID,
    val next: ChallengeAction,
    val challengeTypes: List<String>? = null,
    val data: ObjectNode? = null,
)

private data class PendingStepChallenge(
    val onboarding: Onboarding,
    val flow: Flow,
    val step: StepDefinition,
    val option: ChallengeOption,
)

@ApplicationScoped
class OnboardingService(
    private val flowRegistry: FlowRegistry,
    private val onboardingRepository: OnboardingRepository,
    private val sessionJwtCodec: SessionJwtCodec,
    private val sessionConfig: SessionConfig,
    private val flowResolver: FlowResolver,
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

        val effectiveHistory = loadEffectiveHistory(onboarding.onboardingId)
        val flow = flowRegistry.getFlow(onboarding.flowType, onboarding.flowVersion)
        checkStepCanBeSubmitted(flow, effectiveHistory, submittedStepId)

        val submittedStep = flow.steps.first { it.id == submittedStepId }
        checkChallengeIsSupported(submittedStep)
        val submission = handleStep(submittedStep, userInput)

        if (submittedStep.challenge != null) {
            return requestStepChallenge(onboarding, submittedStep, submittedStep.challenge, submission)
        }

        val updatedHistory = flowResolver.effectiveHistory(effectiveHistory + submittedStepId)
        val nextStep = flowResolver.resolveNextStep(flow, updatedHistory)

        val onboardingStatus = toOnboardingStatus(nextStep)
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
        if (submittedStepId != firstStep.id) throw StepNotAllowedException(submittedStepId)

        checkChallengeIsSupported(firstStep)
        val submission = handleStep(firstStep, userInput)
        val challenge = firstStep.challenge

        return if (challenge == null) {
            createOnboarding(session.onboardingId, flow, submission)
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

        val updatedHistory = flowResolver.effectiveHistory(loadEffectiveHistory(onboardingId) + pending.step.id)
        val nextStep = flowResolver.resolveNextStep(pending.flow, updatedHistory)

        val onboardingStatus = toOnboardingStatus(nextStep)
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
        checkInputFitsSession(input)

        val challengeId = UUID.randomUUID()
        val waitingState = firstStepState.copy(challengeId = challengeId, input = input)
        val waitingSession = session.copy(firstStepState = waitingState)

        val challengeTypes = challenge.options.map { it.type }
        val stepChallenge = StepChallenge(challengeId, ChallengeAction.INITIATE, challengeTypes)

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
        val option = checkNotNull(flow.entryStep.challenge).options.single()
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
        val option = checkNotNull(flow.entryStep.challenge).options.single()
        val result = verifyProof(option, challengeId, proof)

        val submission =
            StepSubmission(
                flow.entryStep.id,
                SubmissionStatus.COMPLETED,
                checkNotNull(firstStepState.input),
                result.details,
                challengeId,
            )

        return createOnboarding(onboardingId, flow, submission)
    }

    private fun createOnboarding(
        onboardingId: UUID,
        flow: Flow,
        firstStepSubmission: StepSubmission,
    ): OnboardingNextStep {
        val nextStep = flowResolver.resolveNextStep(flow, listOf(flow.entryStep.id))

        val expiresAt = Instant.now().plus(sessionConfig.lifetime())
        onboardingRepository.create(
            onboardingId,
            flow.type,
            flow.version,
            expiresAt,
            firstStepSubmission,
            toOnboardingStatus(nextStep),
        )

        val sessionJwt = sessionJwtCodec.issue(OnboardingSession(onboardingId, expiresAt))
        val context = IntegrationContext(onboardingId, flow.type, flow.version)
        logger.debug { "createOnboarding returns [nextStep: ${nextStep.id}]" }

        return OnboardingNextStep(onboardingId, sessionJwt, completeWithIntegration(nextStep, context))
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
        val nextStep = flowResolver.resolveNextStep(flow, loadEffectiveHistory(onboarding.onboardingId))

        logger.debug { "toCurrentNextStep returns [nextStep: ${nextStep.id}]" }
        return toOnboardingNextStep(onboarding, nextStep)
    }

    private fun toInitiatedChallenge(
        step: StepDefinition,
        option: ChallengeOption,
        challengeId: UUID,
        challengeType: String,
    ): StepChallenge {
        if (option.type != challengeType) {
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
        val pendingSubmission = submission.copy(status = SubmissionStatus.PENDING, challengeId = challengeId)
        onboardingRepository.savePendingStep(onboarding.onboardingId, pendingSubmission)

        val challengeTypes = challenge.options.map { it.type }
        val stepChallenge = StepChallenge(challengeId, ChallengeAction.INITIATE, challengeTypes)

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
        val step = flow.steps.first { it.id == stepId }
        val option = checkNotNull(step.challenge).options.single()

        return PendingStepChallenge(onboarding, flow, step, option)
    }

    private fun checkOnboardingDoesNotExist(
        onboardingId: UUID,
        challengeId: UUID,
    ) {
        if (onboardingRepository.findById(onboardingId) != null) throw ChallengeNotFoundException(challengeId)
    }

    private fun checkInputFitsSession(input: ObjectNode) {
        val size = input.toString().toByteArray().size
        if (size > MAXIMUM_SESSION_INPUT_BYTES) throw InputTooLargeException(MAXIMUM_SESSION_INPUT_BYTES)
    }

    private fun checkOnboardingIsInProgress(onboarding: Onboarding) {
        if (onboarding.status != OnboardingStatus.IN_PROGRESS) throw OnboardingEndedException()
    }

    private fun checkStepCanBeSubmitted(
        flow: Flow,
        effectiveHistory: List<String>,
        submittedStepId: String,
    ) {
        val expectedStep = flowResolver.resolveNextStep(flow, effectiveHistory)
        val isNextOrCompleted = submittedStepId == expectedStep.id || submittedStepId in effectiveHistory
        if (!isNextOrCompleted) throw StepNotAllowedException(submittedStepId)
    }

    private fun checkChallengeIsSupported(step: StepDefinition) {
        val optionCount = step.challenge?.options?.size ?: 0
        if (optionCount > 1) throw ChallengeNotSupportedException(step.id)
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

    private fun toOnboardingStatus(step: StepDefinition): OnboardingStatus =
        when (step.type) {
            COMPLETE_ONBOARDING -> OnboardingStatus.COMPLETED
            REJECT_ONBOARDING -> OnboardingStatus.REJECTED
            else -> OnboardingStatus.IN_PROGRESS
        }

    private fun findOnboarding(onboardingId: UUID): Onboarding =
        onboardingRepository.findById(onboardingId) ?: throw OnboardingNotFoundException()

    private fun loadEffectiveHistory(onboardingId: UUID): List<String> {
        val completedStepHistory = onboardingRepository.completedStepHistory(onboardingId)
        val effectiveHistory = flowResolver.effectiveHistory(completedStepHistory)

        return effectiveHistory
    }

    private fun toOnboardingNextStep(
        onboarding: Onboarding,
        nextStep: StepDefinition,
        challenge: StepChallenge? = null,
    ): OnboardingNextStep {
        val context = IntegrationContext(onboarding.onboardingId, onboarding.flowType, onboarding.flowVersion)

        return OnboardingNextStep(
            onboarding.onboardingId,
            sessionJwtCodec.issue(OnboardingSession(onboarding.onboardingId, onboarding.expiresAt)),
            completeWithIntegration(nextStep, context),
            challenge,
        )
    }

    private fun completeWithIntegration(
        step: StepDefinition,
        context: IntegrationContext,
    ): StepDefinition = if (step.type in TERMINAL_STEP_TYPES) integrationExecutor.invoke(step, context) else step
}
