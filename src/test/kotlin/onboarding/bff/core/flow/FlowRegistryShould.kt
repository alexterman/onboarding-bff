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
            .containsExactly("begin", "phone", "address", "pin", "onboarding-completed")
        assertThat(registry.getNewestFlow("BUSINESS").steps.map { it.id }).containsExactly("begin", "company", "done")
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
        "invalid-step-schema.json, /steps/1/schema/type: does not have a value in the enumeration",
        "duplicate-step-ids.json, duplicate step id 'phone'",
        "multiple-entry-steps.json, more than one entry step: begin; email",
        "no-entry-step.json, no entry step: every step has an incoming transition",
        "step-without-outgoing-transition.json, step 'code' has no outgoing transition and is not a terminal step",
        "terminal-step-with-outgoing-transition.json, terminal step 'done' must not have outgoing transitions",
        "unknown-transition-source.json, transition from 'nowhere' is not a step",
        "unknown-transition-target.json, transition to 'nowhere' is not a step",
        "backward-transition-cycle.json, cycle",
        "unreachable-step.json, step 'code' is not reachable from the entry step",
        "no-start-step.json, a flow needs exactly one START step; found 0",
        "two-start-steps.json, a flow needs exactly one START step; found 2",
        "start-step-not-first.json, START step 'begin' must be the first step",
        "start-step-with-input.json, START step 'begin' cannot have input or a challenge yet",
        "start-step-with-challenge.json, START step 'begin' cannot have input or a challenge yet",
        "unknown-provider.json, step 'phone' uses unknown or unconfigured provider 'NOBODY'",
        "challenge-option-without-provider.json, provider",
        "challenge-without-options.json, /steps/1/challenge/options",
        "duplicate-challenge-types.json, step 'phone' has more than one challenge option of type 'OTP_SMS'",
        "challenge-on-terminal-step.json, /steps/2/challenge",
        "challenge-step-type.json, /steps/1/type",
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
