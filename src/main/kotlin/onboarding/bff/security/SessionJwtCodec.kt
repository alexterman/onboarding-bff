package onboarding.bff.security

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
import onboarding.bff.core.exceptions.InvalidSessionException
import java.security.MessageDigest
import java.text.ParseException
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.UUID
import javax.crypto.spec.SecretKeySpec

private val logger = KotlinLogging.logger {}

@ConfigMapping(prefix = "onboarding.session")
interface SessionConfig {
    fun jwtSecret(): String

    fun lifetime(): Duration

    fun startLifetime(): Duration
}

data class OnStartChallenge(
    val flowType: String,
    val flowVersion: Int,
    val challengeId: UUID,
)

data class OnboardingSession(
    val onboardingId: UUID,
    val expiresAt: Instant,
    val onStartChallenge: OnStartChallenge? = null,
)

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
                toOnStartChallenge(claims),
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
        session.onStartChallenge?.let {
            claims
                .claim(FLOW_TYPE, it.flowType)
                .claim(FLOW_VERSION, it.flowVersion)
                .claim(CHALLENGE_ID, it.challengeId.toString())
        }

        return claims.build()
    }

    private fun toOnStartChallenge(claims: JWTClaimsSet): OnStartChallenge? {
        val challengeId = claims.getStringClaim(CHALLENGE_ID) ?: return null

        return OnStartChallenge(
            claims.getStringClaim(FLOW_TYPE),
            claims.getIntegerClaim(FLOW_VERSION),
            UUID.fromString(challengeId),
        )
    }

    private companion object {
        const val ONBOARDING_ID = "onboardingId"
        const val FLOW_TYPE = "flowType"
        const val FLOW_VERSION = "flowVersion"
        const val CHALLENGE_ID = "challengeId"
        const val MINIMUM_SECRET_LENGTH = 32
    }
}
