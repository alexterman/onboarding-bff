package onboarding.bff.core.flow

import io.agroal.api.AgroalDataSource
import io.quarkus.cache.Cache
import io.quarkus.cache.CacheName
import io.quarkus.test.common.QuarkusTestResource
import io.quarkus.test.junit.QuarkusTest
import jakarta.inject.Inject
import onboarding.bff.configs.PostgresTestResource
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
class FlowRegistryShould {
    @Inject
    private lateinit var registry: FlowRegistry

    @CacheName("flows")
    private lateinit var flowCache: Cache

    @Inject
    private lateinit var dataSource: AgroalDataSource

    @AfterEach
    fun cleanUp() {
        dataSource.runSql("DELETE FROM flow_definitions")
        flowCache.invalidateAll().await().indefinitely()
    }

    @Test
    fun `load the active flows from the database`() {
        // Given
        dataSource.insertActiveFlow("customer-onboarding.json")
        dataSource.insertActiveFlow("business-onboarding.json")

        // When / Then
        assertThat(registry.getByType("PERSONAL").steps.map { it.id })
            .containsExactly("phone", "captcha", "initiate-otp", "confirm-otp", "onboarding-completed")
        assertThat(registry.getByType("BUSINESS").steps.map { it.id }).containsExactly("company", "done")
    }

    @Test
    fun `find a flow inserted after an earlier lookup found nothing`() {
        assertThatThrownBy { registry.getByType("PERSONAL") }.isInstanceOf(UnknownFlowTypeException::class.java)

        dataSource.insertActiveFlow("customer-onboarding.json")

        assertThat(registry.getByType("PERSONAL").type).isEqualTo("PERSONAL")
    }

    @Test
    fun `load a flow with an internal step and conditional transitions`() {
        dataSource.insertActiveFlow("internal-step-with-conditions.json")

        assertThatCode { registry.getByType("PERSONAL") }.doesNotThrowAnyException()
    }

    @Test
    fun `refuse an unknown flow type`() {
        assertThatThrownBy { registry.getByType("PERSONAL") }.isInstanceOf(UnknownFlowTypeException::class.java)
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
    )
    fun `refuse to load an invalid stored flow`(
        invalidFlow: String,
        expectedProblem: String,
    ) {
        dataSource.insertActiveFlow("invalid/$invalidFlow")

        assertThatThrownBy { registry.getByType("PERSONAL") }
            .hasMessageContaining("flow_definitions#")
            .hasMessageContaining(expectedProblem.replace(";", ","))
    }
}
