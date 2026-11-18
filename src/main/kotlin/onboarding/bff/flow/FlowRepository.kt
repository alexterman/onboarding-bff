package onboarding.bff.flow

import io.agroal.api.AgroalDataSource
import jakarta.enterprise.context.ApplicationScoped

@ApplicationScoped
class FlowRepository(
    private val dataSource: AgroalDataSource,
) {
    /** Active flow documents keyed by a label ("flow_definitions#id") for error messages. */
    fun findActiveDocuments(): Map<String, String> =
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT id, document::text FROM flow_definitions WHERE active ORDER BY id").use { rows ->
                    buildMap { while (rows.next()) put("flow_definitions#${rows.getLong(1)}", rows.getString(2)) }
                }
            }
        }
}
