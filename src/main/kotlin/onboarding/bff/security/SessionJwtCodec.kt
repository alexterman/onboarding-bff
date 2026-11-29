package onboarding.bff.security

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.JWTVerificationException
import io.github.oshai.kotlinlogging.KotlinLogging
import io.smallrye.config.ConfigMapping
import jakarta.enterprise.context.ApplicationScoped
import onboarding.bff.core.exceptions.InvalidSessionException
import java.time.Duration
import java.time.Instant
import java.util.UUID

private val logger = KotlinLogging.logger {}

@ConfigMapping(prefix = "onboarding.session")
interface SessionConfig {
    fun jwtSecret(): String

    fun lifetime(): Duration
}

@ApplicationScoped
class SessionJwtCodec(
    config: SessionConfig,
) {
    private val algorithm = Algorithm.HMAC256(config.jwtSecret())
    private val verifier = JWT.require(algorithm).build()

    fun issue(
        onboardingId: UUID,
        expiresAt: Instant,
    ): String {
        logger.debug { "issue [onboardingId: $onboardingId, expiresAt: $expiresAt]" }
        val sessionJwt =
            JWT
                .create()
                .withClaim(ONBOARDING_ID, onboardingId.toString())
                .withExpiresAt(expiresAt)
                .sign(algorithm)
        logger.debug { "issue returns a session JWT" }

        return sessionJwt
    }

    fun onboardingIdFrom(sessionJwt: String): UUID {
        logger.debug { "onboardingIdFrom" }
        val onboardingId =
            try {
                UUID.fromString(verifier.verify(sessionJwt).getClaim(ONBOARDING_ID).asString())
            } catch (e: JWTVerificationException) {
                throw InvalidSessionException(e)
            } catch (e: IllegalArgumentException) {
                throw InvalidSessionException(e)
            }
        logger.debug { "onboardingIdFrom returns $onboardingId" }

        return onboardingId
    }

    private companion object {
        const val ONBOARDING_ID = "onboardingId"
    }
}
