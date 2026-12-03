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
    fun `load the active flows from the database`() {
        // Given
        dataSource.insertFlow("customer-onboarding.json")
        dataSource.insertFlow("business-onboarding.json")

        // When / Then
        assertThat(registry.getNewestFlow("PERSONAL").steps.map { it.id })
            .containsExactly("phone", "address", "pin", "onboarding-completed")
        assertThat(registry.getNewestFlow("BUSINESS").steps.map { it.id }).containsExactly("company", "done")
    }

    @Test
    fun `find a flow inserted after an earlier lookup found nothing`() {
        assertThatThrownBy { registry.getNewestFlow("PERSONAL") }.isInstanceOf(UnknownFlowTypeException::class.java)

        dataSource.insertFlow("customer-onboarding.json")

        assertThat(registry.getNewestFlow("PERSONAL").type).isEqualTo("PERSONAL")
    }

    @Test
    fun `load a flow with an internal step and conditional transitions`() {
        dataSource.insertFlow("internal-step-with-conditions.json")

        assertThatCode { registry.getNewestFlow("PERSONAL") }.doesNotThrowAnyException()
    }

    @Test
    fun `use the previous version when the newest one is invalid`() {
        dataSource.insertFlow("customer-onboarding.json")
        dataSource.insertFlow("invalid/broken-newer-version.json")

        assertThat(registry.getNewestFlow("PERSONAL").version).isEqualTo(1)
    }

    @Test
    fun `refuse an unknown flow type`() {
        assertThatThrownBy { registry.getNewestFlow("PERSONAL") }.isInstanceOf(UnknownFlowTypeException::class.java)
    }

    @ParameterizedTest
    @CsvSource(
        "unknown-property.json, verzion",
        "user-input-without-schema.json, schema",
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
        "duplicate-challenge-types.json, step 'phone' has more than one challenge option of type 'OTP_SMS'",
        "challenge-on-terminal-step.json, /steps/1/challenge",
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
        "integration-on-first-step.json, is the first step, which cannot have an integration",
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
        dataSource.insertFlow("invalid/$invalidFlow")

        assertThatThrownBy { registry.getNewestFlow("PERSONAL") }
            .hasMessageContaining("flow_definitions#")
            .hasMessageContaining(expectedProblem.replace(";", ","))
    }
}
