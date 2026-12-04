package onboarding.bff.integrations.rest

import com.fasterxml.jackson.databind.JsonNode
import io.github.oshai.kotlinlogging.KotlinLogging
import io.smallrye.faulttolerance.api.TypedGuard
import jakarta.annotation.PreDestroy
import jakarta.enterprise.context.ApplicationScoped
import jakarta.ws.rs.ProcessingException
import jakarta.ws.rs.client.Client
import jakarta.ws.rs.client.ClientBuilder
import jakarta.ws.rs.client.Entity
import jakarta.ws.rs.core.MultivaluedHashMap
import jakarta.ws.rs.core.Response
import onboarding.bff.core.exceptions.IntegrationCallFailedException
import onboarding.bff.core.exceptions.PermanentIntegrationFailureException
import org.jboss.resteasy.reactive.client.impl.ClientBuilderImpl
import java.net.URI
import java.time.Duration
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private val logger = KotlinLogging.logger {}

data class RestCall(
    val url: String,
    val method: String,
    val headers: Map<String, String>,
    val body: JsonNode,
    val timeout: Duration,
    val retries: Int,
    val accepts: (Int) -> Boolean,
)

data class RestAnswer(
    val status: Int,
    val headers: Map<String, String>,
    val body: String,
)

internal fun toOrigin(url: String): String {
    val uri = URI(url)
    val scheme = uri.scheme.lowercase()
    val port =
        if (uri.port != -1) {
            uri.port
        } else if (scheme == "https") {
            443
        } else {
            80
        }

    return "$scheme://${(uri.host ?: uri.authority).lowercase()}:$port"
}

private data class ClientKey(
    val host: String,
    val timeout: Duration,
)

@ApplicationScoped
class RestIntegrationClient(
    private val config: RestIntegrationConfig,
) {
    private val clients = ConcurrentHashMap<ClientKey, Client>()
    private val hostGuards = ConcurrentHashMap<String, TypedGuard<RestAnswer>>()
    private val retryGuards = ConcurrentHashMap<Int, TypedGuard<RestAnswer>>()

    @PreDestroy
    fun close() {
        clients.values.forEach { it.close() }
    }

    fun call(call: RestCall): RestAnswer {
        logger.debug { "call [method: ${call.method}, url: ${call.url}, retries: ${call.retries}]" }
        val host = toOrigin(call.url)

        return retryGuardFor(call.retries).call {
            hostGuardFor(host).call { send(clientFor(host, call.timeout), call) }
        }
    }

    private fun retryGuardFor(retries: Int): TypedGuard<RestAnswer> =
        retryGuards.computeIfAbsent(retries) {
            val delay = config.retryDelay().toMillis()

            TypedGuard
                .create(RestAnswer::class.java)
                .withDescription("integration-retry")
                .withRetry()
                .maxRetries(retries)
                .maxDuration(0, ChronoUnit.MILLIS)
                .delay(delay, ChronoUnit.MILLIS)
                .jitter(delay / 4, ChronoUnit.MILLIS)
                .retryOn(IntegrationCallFailedException::class.java)
                .done()
                .build()
        }

    private fun hostGuardFor(host: String): TypedGuard<RestAnswer> =
        hostGuards.computeIfAbsent(host) {
            TypedGuard
                .create(RestAnswer::class.java)
                .withDescription("integration:$host")
                .withCircuitBreaker()
                .requestVolumeThreshold(config.breakerRequestVolume())
                .failureRatio(config.breakerFailureRatio())
                .delay(config.breakerOpenDuration().toMillis(), ChronoUnit.MILLIS)
                .failOn(IntegrationCallFailedException::class.java)
                .done()
                .withBulkhead()
                .limit(config.bulkheadLimit())
                .done()
                .build()
        }

    private fun clientFor(
        host: String,
        timeout: Duration,
    ): Client = clients.computeIfAbsent(ClientKey(host, timeout)) { buildClient(timeout) }

    private fun buildClient(timeout: Duration): Client {
        val builder = ClientBuilder.newBuilder() as ClientBuilderImpl
        builder.followRedirects(false)
        builder.clientOptionsCustomizer { options -> options.setMaxPoolSize(config.httpPoolSize()) }

        return builder
            .connectTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
            .readTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
            .build()
    }

    private fun send(
        client: Client,
        call: RestCall,
    ): RestAnswer {
        val headers = MultivaluedHashMap<String, Any>()
        call.headers.forEach { (name, value) -> headers.add(name, value) }
        val request = client.target(call.url).request().headers(headers)
        val hasBody = call.method in setOf("POST", "PUT", "PATCH")

        return try {
            val response =
                if (hasBody) {
                    request.method(
                        call.method,
                        Entity.json(call.body.toString()),
                    )
                } else {
                    request.method(call.method)
                }

            response.use { toAnswerOrFail(it, call) }
        } catch (e: ProcessingException) {
            logger.warn { "Integration call failed [url: ${call.url}, reason: ${e.javaClass.simpleName}]" }
            throw IntegrationCallFailedException("no answer from ${call.url}")
        }
    }

    private fun toAnswerOrFail(
        response: Response,
        call: RestCall,
    ): RestAnswer {
        logger.debug { "Integration answered [url: ${call.url}, status: ${response.status}]" }

        return when {
            call.accepts(response.status) -> toAnswer(response)

            response.status >= 500 -> throw IntegrationCallFailedException("${call.url} answered ${response.status}")

            else -> throw PermanentIntegrationFailureException(
                "${call.url} answered ${response.status}, which is not mapped",
            )
        }
    }

    private fun toAnswer(response: Response): RestAnswer {
        val headers =
            response.headers.entries.associate { (name, values) ->
                name.lowercase() to
                    values.joinToString(",")
            }

        return RestAnswer(response.status, headers, response.readEntity(String::class.java).orEmpty())
    }
}
