package onboarding.bff.core.flow

import io.agroal.api.AgroalDataSource
import io.quarkus.cache.Cache
import io.quarkus.cache.CacheName
import io.quarkus.test.common.QuarkusTestResource
import io.quarkus.test.junit.QuarkusTest
import jakarta.inject.Inject
import onboarding.bff.configs.PostgresTestResource
import onboarding.bff.configs.RecaptchaTestResource
import onboarding.bff.core.exceptions.UnknownFlowTypeException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

@QuarkusTest
@QuarkusTestResource(PostgresTestResource::class)
@QuarkusTestResource(RecaptchaTestResource::class)
class FlowRegistryShould {
    @Inject
    private lateinit var registry: FlowRegistry

    @CacheName("newest-flows")
    private lateinit var newestFlowCache: Cache

    @Inject
    private lateinit var dataSource: AgroalDataSource

    @AfterEach
    fun cleanUp() {
        dataSource.runSql("DELETE FROM flow_definitions")
        newestFlowCache.invalidateAll().await().indefinitely()
    }

    @Test
    fun `find a flow inserted after an earlier lookup found nothing`() {
        // Given
        assertThatThrownBy { registry.getNewestFlow("PERSONAL") }.isInstanceOf(UnknownFlowTypeException::class.java)

        // When
        dataSource.insertFlow("customer-onboarding.json")

        // Then
        assertThat(registry.getNewestFlow("PERSONAL").type).isEqualTo("PERSONAL")
    }

    @Test
    fun `load a flow with an internal step and conditional transitions`() {
        // Given
        dataSource.insertFlow("internal-risk-check.json")

        // When
        val loading = { registry.getNewestFlow("RISKED") }

        // Then
        assertThatCode { loading() }.doesNotThrowAnyException()
    }

    @Test
    fun `use the previous version when the newest one is invalid`() {
        // Given
        dataSource.insertFlow("customer-onboarding.json")
        dataSource.insertFlow("invalid/broken-newer-version.json")

        // When
        val flow = registry.getNewestFlow("PERSONAL")

        // Then
        assertThat(flow.version).isEqualTo(1)
    }

    @ParameterizedTest
    @CsvSource(
        "unknown-property.json, verzion",
        "user-input-without-schema.json, schema",
        "challenge-confirm-schema-invalid.json, /steps/0/challenge/options/0/confirmSchema/type: does not have a value in the enumeration",
        "invalid-step-schema.json, /steps/0/schema/type: does not have a value in the enumeration",
        "duplicate-step-ids.json, duplicate step id 'phone'",
        "multiple-entry-steps.json, more than one entry step: email; phone",
        "no-entry-step.json, no entry step: every step has an incoming transition",
        "step-without-outgoing-transition.json, step 'code' has no outgoing transition and is not a terminal step",
        "terminal-step-with-outgoing-transition.json, terminal step 'done' must not have outgoing transitions",
        "unknown-transition-source.json, transition from 'nowhere' is not a step",
        "unknown-transition-target.json, transition to 'nowhere' is not a step",
        "backward-transition-cycle.json, cycle",
        "unreachable-step.json, step 'code' is not reachable from the entry step",
        "unknown-provider.json, step 'phone' uses unknown or unconfigured provider 'NOBODY'",
        "challenge-option-without-provider.json, provider",
        "challenge-without-options.json, /steps/0/challenge/options",
        "two-challenge-options.json, step 'phone' has more than one challenge option, which is not supported yet",
        "condition-with-syntax-error.json, is invalid",
        "condition-with-unknown-name.json, is invalid",
        "condition-reads-raw-response.json, is invalid",
        "condition-not-boolean.json, is invalid",
        "condition-target-unknown.json, is not a step",
        "two-transitions-from-one-step.json, has more than one outgoing transition",
        "internal-without-integration.json, is INTERNAL and has no integration",
        "async-integration.json, which is not supported yet",
        "tampering-field-not-required.json, must be a required field of its schema",
        "ignored-field-not-in-schema.json, is not a property of its schema",
        "tampering-field-not-a-string.json, must be a string in its schema",
        "tampering-field-in-input-payload.json, tamperingProtection field 'termsText' is in inputPayload",
        "rest-option-without-confirm.json, uses provider REST and needs confirm",
        "rest-confirm-rule-without-outcome.json, needs an outcome",
        "rest-initiate-rule-with-outcome.json, must not have an outcome",
        "rest-unknown-input-field.json, uses unknown placeholder",
        "rest-input-field-is-ignored.json, uses unknown placeholder",
        "data-contract-with-store-response.json, storeResponse",
        "provider-that-is-not-rest-with-initiate.json, its provider is not REST",
        "integration-rule-with-outcome.json, must not have an outcome",
        "stored-value-from-unknown-step.json, uses unknown placeholder",
        "stored-value-not-in-schema.json, uses unknown placeholder",
        "stored-value-from-ignored-field.json, uses unknown placeholder",
        "stored-value-on-first-step.json, uses unknown placeholder",
        "duplicate-challenge-types.json, step 'phone' has more than one challenge option of type 'OTP_SMS'",
        "challenge-on-terminal-step.json, /steps/1/challenge",
        "input-payload-on-terminal-step.json, /steps/1/inputPayload",
        "challenge-step-type.json, /steps/0/type",
        "integration-without-method.json, method",
        "integration-without-retries.json, retries",
        "integration-without-timeout.json, timeoutSeconds",
        "integration-without-response.json, response",
        "integration-empty-response-rules.json, response",
        "integration-response-rule-without-status.json, status",
        "integration-response-bad-path.json, is not a valid JSONPath",
        "integration-response-overlapping-status.json, is in more than one response rule",
        "integration-response-unknown-source.json, is not one of",
        "integration-response-body-without-path.json, a body source needs a path",
        "integration-response-bad-template.json, is not a valid JSONPath",
        "integration-response-unknown-key.json, has an unknown key",
        "challenge-without-pass-through.json, passThroughOnTechnicalError",
        "terminal-first-step.json, the first step 'done' must be a USER_INPUT step, not COMPLETE_ONBOARDING",
        "internal-first-step.json, the first step 'risk' must be a USER_INPUT step, not INTERNAL",
        "integration-unknown-placeholder.json, step 'completed' uses unknown placeholder '\${nobody}'",
        "integration-unset-environment-variable.json, uses unknown placeholder '\${env.NOT_SET_ANYWHERE}'",
    )
    fun `refuse to load an invalid stored flow`(
        invalidFlow: String,
        expectedProblem: String,
    ) {
        // Given
        dataSource.insertFlow("invalid/$invalidFlow")

        // When
        val loading = { registry.getNewestFlow("PERSONAL") }

        // Then
        assertThatThrownBy { loading() }
            .hasMessageContaining("flow_definitions#")
            .hasMessageContaining(expectedProblem.replace(";", ","))
    }
}
