package onboarding.bff.core.flow

import io.agroal.api.AgroalDataSource

fun flowJson(name: String): String = object {}.javaClass.getResource("/flows/$name")!!.readText()

fun integrationAnswer(name: String): String = object {}.javaClass.getResource("/integration-answers/$name")!!.readText()

fun AgroalDataSource.insertFlow(name: String) {
    connection.use { connection ->
        connection.prepareStatement("INSERT INTO flow_definitions (document) VALUES (?::jsonb)").use {
            it.setString(1, flowJson(name))
            it.executeUpdate()
        }
    }
}

fun AgroalDataSource.runSql(sql: String) {
    connection.use { it.createStatement().use { statement -> statement.execute(sql) } }
}

fun AgroalDataSource.countRows(sql: String): Int =
    connection.use {
        it.createStatement().use { s ->
            s.executeQuery(sql).use { rows ->
                rows.next()
                rows.getInt(1)
            }
        }
    }
