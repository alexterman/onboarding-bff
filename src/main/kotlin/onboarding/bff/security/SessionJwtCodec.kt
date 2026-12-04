package onboarding.bff.security

import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.nimbusds.jose.EncryptionMethod
import com.nimbusds.jose.JOSEException
import com.nimbusds.jose.JWEAlgorithm
import com.nimbusds.jose.JWEHeader
import com.nimbusds.jose.crypto.DirectDecrypter
import com.nimbusds.jose.crypto.DirectEncrypter
import com.nimbusds.jwt.EncryptedJWT
import com.nimbusds.jwt.JWTClaimsSet
import io.github.oshai.kotlinlogging.KotlinLogging
import io.quarkus.runtime.Startup
import io.smallrye.config.ConfigMapping
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.exceptions.InputTamperedException
import onboarding.bff.core.exceptions.InputTooLargeException
import onboarding.bff.core.exceptions.InvalidSessionException
import onboarding.bff.core.flow.StepDefinition
import java.security.MessageDigest
import java.text.ParseException
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.UUID
import javax.crypto.spec.SecretKeySpec

private val logger = KotlinLogging.logger {}
private val mapper = jacksonObjectMapper()

@ConfigMapping(prefix = "onboarding.session")
interface SessionConfig {
    fun jwtSecret(): String

    fun lifetime(): Duration

    fun startLifetime(): Duration
}

data class FirstStepState(
    val flowType: String,
    val flowVersion: Int,
    val challengeId: UUID? = null,
    val input: ObjectNode? = null,
) {
    fun waitingFor(
        challengeId: UUID,
        input: ObjectNode,
    ): FirstStepState {
        if (input.toString().toByteArray().size > MAXIMUM_INPUT_BYTES) throw InputTooLargeException(MAXIMUM_INPUT_BYTES)

        return copy(challengeId = challengeId, input = input)
    }

    companion object {
        const val MAXIMUM_INPUT_BYTES = 4096
    }
}

data class TextSignature(
    val stepId: String,
    val signature: String,
)

data class OnboardingSession(
    val onboardingId: UUID,
    val expiresAt: Instant,
    val firstStepState: FirstStepState? = null,
    val textSignature: TextSignature? = null,
) {
    fun copyWithStepTextSignature(step: StepDefinition): OnboardingSession =
        copy(
            textSignature =
                step.tamperingProtection?.let {
                    TextSignature(step.id, it.signText(step.payload ?: JsonNodeFactory.instance.objectNode()))
                },
        )

    fun checkInputMatchesTextSignature(
        step: StepDefinition,
        input: ObjectNode,
    ) {
        val protection = step.tamperingProtection ?: return
        val matchesSignature = textSignature?.let { it.stepId == step.id && it.signature == protection.signText(input) }
        if (matchesSignature != true) throw InputTamperedException(step.id)
    }
}

@Startup
@ApplicationScoped
class SessionJwtCodec(
    config: SessionConfig,
) {
    init {
        require(config.jwtSecret().length >= MINIMUM_SECRET_LENGTH) {
            "SESSION_JWT_SECRET must be at least $MINIMUM_SECRET_LENGTH characters"
        }
    }

    private val key = toEncryptionKey(config.jwtSecret())

    fun issue(session: OnboardingSession): String {
        logger.debug { "issue $session" }
        val header = JWEHeader(JWEAlgorithm.DIR, EncryptionMethod.A256GCM)
        val token = EncryptedJWT(header, toClaims(session))
        token.encrypt(DirectEncrypter(key))
        logger.debug { "issue returns a session JWT" }

        return token.serialize()
    }

    fun read(sessionJwt: String): OnboardingSession {
        logger.debug { "read" }
        val claims = decrypt(sessionJwt)
        val expiresAt = claims.expirationTime.toInstant()
        if (!expiresAt.isAfter(Instant.now())) throw InvalidSessionException("expired")

        val session =
            OnboardingSession(
                UUID.fromString(claims.getStringClaim(ONBOARDING_ID)),
                expiresAt,
                toFirstStepState(claims),
                toTextSignature(claims),
            )
        logger.debug { "read returns $session" }

        return session
    }

    private fun toEncryptionKey(secret: String): SecretKeySpec {
        val digest = MessageDigest.getInstance("SHA-256").digest(secret.toByteArray())

        return SecretKeySpec(digest, "AES")
    }

    private fun decrypt(sessionJwt: String): JWTClaimsSet =
        try {
            val token = EncryptedJWT.parse(sessionJwt)
            token.decrypt(DirectDecrypter(key))
            token.jwtClaimsSet
        } catch (e: ParseException) {
            throw InvalidSessionException(e.javaClass.simpleName)
        } catch (e: JOSEException) {
            throw InvalidSessionException(e.javaClass.simpleName)
        }

    private fun toClaims(session: OnboardingSession): JWTClaimsSet {
        val claims =
            JWTClaimsSet
                .Builder()
                .claim(ONBOARDING_ID, session.onboardingId.toString())
                .expirationTime(Date.from(session.expiresAt))
        session.firstStepState?.let { state ->
            claims.claim(FLOW_TYPE, state.flowType).claim(FLOW_VERSION, state.flowVersion)
            state.challengeId?.let { claims.claim(CHALLENGE_ID, it.toString()) }
            state.input?.let { claims.claim(INPUT, it.toString()) }
        }

        session.textSignature?.let { claims.claim(SIGNATURE_STEP_ID, it.stepId).claim(SIGNATURE_VALUE, it.signature) }

        return claims.build()
    }

    private fun toTextSignature(claims: JWTClaimsSet): TextSignature? {
        val stepId = claims.getStringClaim(SIGNATURE_STEP_ID) ?: return null

        return TextSignature(stepId, claims.getStringClaim(SIGNATURE_VALUE))
    }

    private fun toFirstStepState(claims: JWTClaimsSet): FirstStepState? {
        val flowType = claims.getStringClaim(FLOW_TYPE) ?: return null

        return FirstStepState(
            flowType,
            claims.getIntegerClaim(FLOW_VERSION),
            claims.getStringClaim(CHALLENGE_ID)?.let { UUID.fromString(it) },
            claims.getStringClaim(INPUT)?.let { mapper.readValue<ObjectNode>(it) },
        )
    }

    private companion object {
        const val ONBOARDING_ID = "onboardingId"
        const val FLOW_TYPE = "flowType"
        const val FLOW_VERSION = "flowVersion"
        const val CHALLENGE_ID = "challengeId"
        const val INPUT = "input"
        const val SIGNATURE_STEP_ID = "textSignatureStepId"
        const val SIGNATURE_VALUE = "textSignatureValue"
        const val MINIMUM_SECRET_LENGTH = 32
    }
}
