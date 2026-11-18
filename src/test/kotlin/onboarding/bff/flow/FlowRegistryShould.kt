package onboarding.bff.flow

import io.agroal.api.AgroalDataSource
import io.quarkus.test.common.QuarkusTestResource
import io.quarkus.test.junit.QuarkusTest
import jakarta.inject.Inject
import onboarding.bff.configs.PostgresTestResource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

@QuarkusTest
@QuarkusTestResource(PostgresTestResource::class)
class FlowRegistryShould {
    @Inject
    private lateinit var registry: FlowRegistry

    @Inject
    private lateinit var dataSource: AgroalDataSource

    @AfterEach
    fun cleanUp() {
        dataSource.connection.use { it.createStatement().use { s -> s.execute("DELETE FROM flow_definitions") } }
        registry.reload()
    }

    private fun insertFlow(name: String) {
        dataSource.connection.use { connection ->
            connection.prepareStatement("INSERT INTO flow_definitions (document) VALUES (?::jsonb)").use {
                it.setString(1, flowJson(name))
                it.executeUpdate()
            }
        }
    }

    @Test
    fun `load the active flows from the database`() {
        // Given
        insertFlow("customer-onboarding.json")
        insertFlow("business-onboarding.json")

        // When
        registry.reload()

        // Then
        assertThat(registry.findByType("PERSONAL")!!.steps.map { it.id })
            .containsExactly("phone", "captcha", "initiate-otp", "confirm-otp")
        assertThat(registry.findByType("BUSINESS")!!.steps.map { it.id }).containsExactly("company")
    }

    @Test
    fun `know nothing about an unconfigured type`() {
        insertFlow("customer-onboarding.json")

        registry.reload()

        assertThat(registry.findByType("UNKNOWN")).isNull()
    }

    @Test
    fun `refuse to load an invalid stored flow`() {
        insertFlow("invalid/multiple-entry-steps.json")

        assertThatThrownBy { registry.reload() }.hasMessageContaining("more than one entry step")
    }
}
