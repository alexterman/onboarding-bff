package onboarding.bff.core.onboarding

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance
import onboarding.bff.core.challenges.ChallengeAction
import onboarding.bff.core.challenges.ChallengeCall
import onboarding.bff.core.challenges.ChallengeProviders
import onboarding.bff.core.challenges.ChallengeResult
import onboarding.bff.core.challenges.ChallengeStatus
import onboarding.bff.core.challenges.PendingStepChallenge
import onboarding.bff.core.challenges.StepChallenge
import onboarding.bff.core.exceptions.ChallengeFailedException
import onboarding.bff.core.exceptions.ChallengeNotFoundException
import onboarding.bff.core.exceptions.ConditionEvaluationException
import onboarding.bff.core.exceptions.OnboardingEndedException
import onboarding.bff.core.exceptions.OnboardingFailedException
import onboarding.bff.core.exceptions.OnboardingNotFoundException
import onboarding.bff.core.exceptions.PermanentIntegrationFailureException
import onboarding.bff.core.exceptions.StepNotAllowedException
import onboarding.bff.core.exceptions.StepTypeNotSupportedException
import onboarding.bff.core.flow.COMPLETE_ONBOARDING
import onboarding.bff.core.flow.Challenge
import onboarding.bff.core.flow.ChallengeOption
import onboarding.bff.core.flow.CompletedStep
import onboarding.bff.core.flow.Flow
import onboarding.bff.core.flow.FlowRegistry
import onboarding.bff.core.flow.INTERNAL
import onboarding.bff.core.flow.StepDefinition
import onboarding.bff.core.integrations.IntegrationContext
import onboarding.bff.core.integrations.IntegrationExecutor
import onboarding.bff.core.steps.StepHandler
import onboarding.bff.core.steps.StepInputValidator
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
    private val inputValidator: StepInputValidator,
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
        return buildResponse(session, runFirstStepIntegration(onboardingId, flow.type, flow.version, flow.entryStep))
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
            onboarding != null -> submitLaterStep(session, onboarding, submittedStepId, userInput)
            firstStepState != null -> submitFirstStep(session, firstStepState, submittedStepId, userInput)
            else -> throw OnboardingNotFoundException()
        }
    }

    private fun submitLaterStep(
        session: OnboardingSession,
        onboarding: Onboarding,
        submittedStepId: String,
        userInput: ObjectNode,
    ): OnboardingNextStep {
        checkOnboardingIsInProgress(onboarding)

        val flow = flowRegistry.getFlow(onboarding.flowType, onboarding.flowVersion)
        val completedSteps = onboardingRepository.completedSteps(onboarding.onboardingId)
        val submittedStep = flow.submit(submittedStepId, completedSteps)
        val handled = handleStep(submittedStep, userInput)
        session.checkInputMatchesTextSignature(submittedStep, handled.input)
        val submission = handled.copyWithInput(submittedStep.buildInputToSave(handled.input))

        if (submittedStep.challenge != null) {
            return requestStepChallenge(onboarding, submittedStep, submittedStep.challenge, submission)
        }

        val completed = completedSteps + submission.toCompletedStep()
        val nextStep = findNextStepOrFailOnboarding(onboarding.onboardingId, flow, completed)
        val onboardingStatus = nextStep.onboardingStatus
        onboardingRepository.saveCompletedStep(onboarding.onboardingId, submission, onboardingStatus)

        logger.debug { "submitStep returns [nextStep: ${nextStep.id}, onboardingStatus: $onboardingStatus]" }
        return toOnboardingNextStep(onboarding, runInternalSteps(onboarding.onboardingId, flow, nextStep, completed))
    }

    private fun submitFirstStep(
        session: OnboardingSession,
        firstStepState: FirstStepState,
        submittedStepId: String,
        userInput: ObjectNode,
    ): OnboardingNextStep {
        val flow = flowRegistry.getFlow(firstStepState.flowType, firstStepState.flowVersion)
        val firstStep = flow.submitFirst(submittedStepId)

        val handled = handleStep(firstStep, userInput)
        session.checkInputMatchesTextSignature(firstStep, handled.input)
        val submission = handled.copyWithInput(firstStep.buildInputToSave(handled.input))
        val challenge = firstStep.challenge

        return if (challenge == null) {
            createOnboarding(
                session.onboardingId,
                flow,
                submission,
            )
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
        val challenge =
            toInitiatedChallenge(pending.step, pending.buildChallengeCall(challengeId), challengeType)

        logger.debug { "initiateStepChallenge returns [stepId: ${pending.step.id}, next: ${challenge.next}]" }
        return toOnboardingNextStep(pending.onboarding, pending.step, challenge)
    }

    private fun confirmStepChallenge(
        onboardingId: UUID,
        challengeId: UUID,
        proof: ObjectNode,
    ): OnboardingNextStep {
        val pending = findPendingStepChallenge(onboardingId, challengeId)
        inputValidator.validateProof(pending.step, pending.option.confirmSchema, proof)
        val result = verifyProof(pending.buildChallengeCall(challengeId), proof)

        val details = result.details
        val completed =
            onboardingRepository.completedSteps(onboardingId) +
                CompletedStep(pending.step.id, pending.submission.input, details)
        val nextStep = findNextStepOrFailOnboarding(onboardingId, pending.flow, completed)

        val onboardingStatus = nextStep.onboardingStatus
        onboardingRepository.completePendingStep(onboardingId, challengeId, details, onboardingStatus)

        logger.debug { "confirmStepChallenge returns [nextStep: ${nextStep.id}, onboardingStatus: $onboardingStatus]" }
        return toOnboardingNextStep(
            pending.onboarding,
            runInternalSteps(onboardingId, pending.flow, nextStep, completed),
        )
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

        val stepChallenge = StepChallenge(challengeId, ChallengeAction.INITIATE_CHALLENGE, challenge.types)

        logger.debug { "submitStep returns [stepId: ${firstStep.id}, next: ${stepChallenge.next}]" }
        val presentedStep =
            runFirstStepIntegration(
                session.onboardingId,
                firstStepState.flowType,
                firstStepState.flowVersion,
                firstStep,
            )

        return buildResponse(waitingSession, presentedStep, stepChallenge)
    }

    private fun initiateFirstStepChallenge(
        session: OnboardingSession,
        firstStepState: FirstStepState,
        challengeId: UUID,
        challengeType: String,
    ): OnboardingNextStep {
        checkOnboardingDoesNotExist(session.onboardingId, challengeId)
        val flow = flowRegistry.getFlow(firstStepState.flowType, firstStepState.flowVersion)
        val call = buildFirstStepChallengeCall(session.onboardingId, flow, firstStepState, challengeId)
        val challenge = toInitiatedChallenge(flow.entryStep, call, challengeType)

        logger.debug { "initiateChallenge returns [stepId: ${flow.entryStep.id}, next: ${challenge.next}]" }
        val presentedStep = runFirstStepIntegration(session.onboardingId, flow.type, flow.version, flow.entryStep)

        return buildResponse(session, presentedStep, challenge)
    }

    private fun confirmFirstStepChallenge(
        onboardingId: UUID,
        firstStepState: FirstStepState,
        challengeId: UUID,
        proof: ObjectNode,
    ): OnboardingNextStep {
        checkOnboardingDoesNotExist(onboardingId, challengeId)
        val flow = flowRegistry.getFlow(firstStepState.flowType, firstStepState.flowVersion)
        val call = buildFirstStepChallengeCall(onboardingId, flow, firstStepState, challengeId)
        inputValidator.validateProof(flow.entryStep, call.option.confirmSchema, proof)
        val result = verifyProof(call, proof)

        val input = checkNotNull(firstStepState.input)
        val submission =
            StepSubmission.completed(
                flow.entryStep.id,
                input,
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
        val nextStep = flow.nextStep(listOf(firstStepSubmission.toCompletedStep()))

        val expiresAt = Instant.now().plus(sessionConfig.lifetime())
        onboardingRepository.create(
            onboardingId,
            flow.type,
            flow.version,
            expiresAt,
            firstStepSubmission,
            nextStep.onboardingStatus,
        )

        val visibleStep =
            runInternalSteps(onboardingId, flow, nextStep, listOf(firstStepSubmission.toCompletedStep()))
        val context = buildIntegrationContext(onboardingId, flow)
        logger.debug { "createOnboarding returns [nextStep: ${visibleStep.id}]" }

        return buildResponse(
            OnboardingSession(onboardingId, expiresAt),
            runIntegrationOrFailOnboarding(onboardingId, visibleStep, context),
        )
    }

    private fun toFirstStep(
        session: OnboardingSession,
        firstStepState: FirstStepState,
    ): OnboardingNextStep {
        val flow = flowRegistry.getFlow(firstStepState.flowType, firstStepState.flowVersion)

        val pendingChallenge =
            firstStepState.challengeId?.let {
                StepChallenge(it, ChallengeAction.INITIATE_CHALLENGE, flow.entryStep.challenge?.types)
            }

        return buildResponse(
            session,
            runFirstStepIntegration(session.onboardingId, flow.type, flow.version, flow.entryStep),
            pendingChallenge,
        )
    }

    private fun toCurrentNextStep(onboarding: Onboarding): OnboardingNextStep {
        if (onboarding.status == OnboardingStatus.FAILED) throw OnboardingFailedException()

        val flow = flowRegistry.getFlow(onboarding.flowType, onboarding.flowVersion)
        val pendingStep =
            onboardingRepository
                .findLatestPendingStep(onboarding.onboardingId)
                ?.takeIf { onboarding.status == OnboardingStatus.IN_PROGRESS }
        if (pendingStep != null) return toPendingChallengeStep(onboarding, flow, pendingStep)

        val completedSteps = onboardingRepository.completedSteps(onboarding.onboardingId)
        val nextStep =
            runInternalSteps(
                onboarding.onboardingId,
                flow,
                findNextStepOrFailOnboarding(onboarding.onboardingId, flow, completedSteps),
                completedSteps,
            )

        logger.debug { "toCurrentNextStep returns [nextStep: ${nextStep.id}]" }
        return toOnboardingNextStep(onboarding, nextStep)
    }

    private fun toPendingChallengeStep(
        onboarding: Onboarding,
        flow: Flow,
        pendingStep: StepSubmission,
    ): OnboardingNextStep {
        val step = flow.step(pendingStep.stepId)
        val challenge =
            StepChallenge(
                checkNotNull(pendingStep.challengeId),
                ChallengeAction.INITIATE_CHALLENGE,
                step.challenge?.types,
            )

        logger.debug { "toPendingChallengeStep returns [stepId: ${step.id}, challengeId: ${challenge.challengeId}]" }
        return toOnboardingNextStep(onboarding, step, challenge)
    }

    private fun toInitiatedChallenge(
        step: StepDefinition,
        call: ChallengeCall,
        challengeType: String,
    ): StepChallenge {
        if (!call.option.accepts(challengeType)) {
            throw ChallengeFailedException("type '$challengeType' is not an option of step '${step.id}'")
        }
        val data = challengeProviders.get(call.option.provider).initiate(call)

        return StepChallenge(
            call.challengeId,
            ChallengeAction.CONFIRM_CHALLENGE,
            data = data,
            schema = call.option.confirmSchema,
        )
    }

    private fun buildFirstStepChallengeCall(
        onboardingId: UUID,
        flow: Flow,
        firstStepState: FirstStepState,
        challengeId: UUID,
    ): ChallengeCall =
        ChallengeCall(
            challengeId,
            flow.entryStep.challengeOption,
            checkNotNull(firstStepState.input),
            IntegrationContext(onboardingId, flow.type, flow.version),
        )

    private fun verifyProof(
        call: ChallengeCall,
        proof: ObjectNode,
    ): ChallengeResult {
        val result = challengeProviders.get(call.option.provider).confirm(call, proof)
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

        val stepChallenge = StepChallenge(challengeId, ChallengeAction.INITIATE_CHALLENGE, challenge.types)

        logger.debug { "submitStep returns [stepId: ${step.id}, next: ${stepChallenge.next}]" }
        return toOnboardingNextStep(onboarding, step, stepChallenge)
    }

    private fun findPendingStepChallenge(
        onboardingId: UUID,
        challengeId: UUID,
    ): PendingStepChallenge {
        val onboarding = findOnboarding(onboardingId)
        checkOnboardingIsInProgress(onboarding)

        val submission =
            onboardingRepository.findPendingStep(onboardingId, challengeId)
                ?: throw ChallengeNotFoundException(challengeId)

        val flow = flowRegistry.getFlow(onboarding.flowType, onboarding.flowVersion)
        val step = flow.step(submission.stepId)

        return PendingStepChallenge(onboarding, flow, step, step.challengeOption, submission)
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

    private tailrec fun runInternalSteps(
        onboardingId: UUID,
        flow: Flow,
        nextStep: StepDefinition,
        completedSteps: List<CompletedStep>,
    ): StepDefinition {
        if (nextStep.type != INTERNAL) return nextStep

        val context =
            IntegrationContext(onboardingId, flow.type, flow.version, flow.effectiveHistory(completedSteps))
        val ranStep =
            try {
                integrationExecutor.run(nextStep, context)
            } catch (e: PermanentIntegrationFailureException) {
                throw markOnboardingFailed(onboardingId, e)
            }
        val submission =
            StepSubmission.completed(nextStep.id, JsonNodeFactory.instance.objectNode(), ranStep.payload)
        val completed = completedSteps + submission.toCompletedStep()
        val following = findNextStepOrFailOnboarding(onboardingId, flow, completed)
        onboardingRepository.saveCompletedStep(onboardingId, submission, following.onboardingStatus)

        logger.debug { "runInternalSteps ran [stepId: ${nextStep.id}, nextStep: ${following.id}]" }
        return runInternalSteps(onboardingId, flow, following, completed)
    }

    private fun runFirstStepIntegration(
        onboardingId: UUID,
        flowType: String,
        flowVersion: Int,
        firstStep: StepDefinition,
    ): StepDefinition = integrationExecutor.run(firstStep, IntegrationContext(onboardingId, flowType, flowVersion))

    private fun findNextStepOrFailOnboarding(
        onboardingId: UUID,
        flow: Flow,
        completedSteps: List<CompletedStep>,
    ): StepDefinition =
        try {
            flow.nextStep(completedSteps)
        } catch (e: ConditionEvaluationException) {
            throw markOnboardingFailed(onboardingId, e)
        }

    private fun markOnboardingFailed(
        onboardingId: UUID,
        cause: Exception,
    ): OnboardingFailedException {
        onboardingRepository.markFailed(onboardingId)

        return OnboardingFailedException(cause)
    }

    private fun runIntegrationOrFailOnboarding(
        onboardingId: UUID,
        step: StepDefinition,
        context: IntegrationContext,
    ): StepDefinition =
        try {
            integrationExecutor.run(step, context)
        } catch (e: PermanentIntegrationFailureException) {
            if (step.isTerminal) throw e

            throw markOnboardingFailed(onboardingId, e)
        }

    private fun buildIntegrationContext(
        onboardingId: UUID,
        flow: Flow,
    ): IntegrationContext =
        IntegrationContext(
            onboardingId,
            flow.type,
            flow.version,
            flow.effectiveHistory(onboardingRepository.completedSteps(onboardingId)),
        )

    private fun toOnboardingNextStep(
        onboarding: Onboarding,
        nextStep: StepDefinition,
        challenge: StepChallenge? = null,
    ): OnboardingNextStep {
        val flow = flowRegistry.getFlow(onboarding.flowType, onboarding.flowVersion)
        val context = buildIntegrationContext(onboarding.onboardingId, flow)

        return buildResponse(
            OnboardingSession(onboarding.onboardingId, onboarding.expiresAt),
            runIntegrationOrFailOnboarding(onboarding.onboardingId, nextStep, context),
            challenge,
        )
    }

    private fun buildResponse(
        session: OnboardingSession,
        presentedStep: StepDefinition,
        challenge: StepChallenge? = null,
    ): OnboardingNextStep =
        OnboardingNextStep(
            session.onboardingId,
            sessionJwtCodec.issue(session.copyWithStepTextSignature(presentedStep)),
            presentedStep,
            challenge,
        )
}
