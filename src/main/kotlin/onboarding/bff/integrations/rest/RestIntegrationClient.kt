package onboarding.bff.integrations.rest

import com.fasterxml.jackson.databind.JsonNode
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.annotation.PreDestroy
import jakarta.enterprise.context.ApplicationScoped
import jakarta.ws.rs.ProcessingException
import jakarta.ws.rs.client.Client
import jakarta.ws.rs.client.ClientBuilder
import jakarta.ws.rs.client.Entity
import jakarta.ws.rs.core.MultivaluedHashMap
import jakarta.ws.rs.core.Response
import onboarding.bff.core.exceptions.IntegrationUnavailableException
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.jboss.resteasy.reactive.client.impl.ClientBuilderImpl
import java.net.URI
import java.time.Duration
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

private data class ClientKey(
    val host: String,
    val timeout: Duration,
)

@ApplicationScoped
class RestIntegrationClient(
    @param:ConfigProperty(name = "onboarding.integration.http-pool-size") private val poolSize: Int,
) {
    private val clients = ConcurrentHashMap<ClientKey, Client>()

    @PreDestroy
    fun close() {
        clients.values.forEach { it.close() }
    }

    fun call(call: RestCall): RestAnswer {
        logger.debug { "call [method: ${call.method}, url: ${call.url}, retries: ${call.retries}]" }
        val attempts = call.retries + 1

        repeat(attempts) { attempt ->
            val answer = attemptOnce(call, attempt + 1)
            if (answer != null) return answer
        }

        throw IntegrationUnavailableException("no answer from ${call.url} after $attempts attempts")
    }

    private fun attemptOnce(
        call: RestCall,
        attempt: Int,
    ): RestAnswer? =
        try {
            send(clientFor(call), call, attempt)
        } catch (e: ProcessingException) {
            logger.warn {
                "Integration call failed [url: ${call.url}, attempt: $attempt, reason: ${e.javaClass.simpleName}]"
            }
            null
        }

    private fun clientFor(call: RestCall): Client {
        val uri = URI(call.url)

        return clients.computeIfAbsent(ClientKey("${uri.scheme}://${uri.authority}", call.timeout)) {
            buildClient(call.timeout)
        }
    }

    private fun buildClient(timeout: Duration): Client {
        val builder = ClientBuilder.newBuilder() as ClientBuilderImpl
        builder.followRedirects(false)
        builder.clientOptionsCustomizer { options -> options.setMaxPoolSize(poolSize) }

        return builder
            .connectTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
            .readTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
            .build()
    }

    private fun send(
        client: Client,
        call: RestCall,
        attempt: Int,
    ): RestAnswer? {
        val headers = MultivaluedHashMap<String, Any>()
        call.headers.forEach { (name, value) -> headers.add(name, value) }
        val request = client.target(call.url).request().headers(headers)
        val hasBody = call.method in setOf("POST", "PUT", "PATCH")
        val response =
            if (hasBody) request.method(call.method, Entity.json(call.body.toString())) else request.method(call.method)

        return response.use {
            logger.debug { "Integration answered [url: ${call.url}, attempt: $attempt, status: ${it.status}]" }
            when {
                call.accepts(it.status) -> toAnswer(it)
                it.status >= 500 -> null
                else -> throw IntegrationUnavailableException("${call.url} answered ${it.status}, which is not mapped")
            }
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
