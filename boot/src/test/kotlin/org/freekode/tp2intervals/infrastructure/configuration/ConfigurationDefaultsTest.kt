package org.freekode.tp2intervals.infrastructure.configuration

import liquibase.Contexts
import liquibase.ChecksumVersion
import liquibase.LabelExpression
import liquibase.Liquibase
import liquibase.change.core.InsertDataChange
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.integration.spring.SpringResourceAccessor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.core.io.DefaultResourceLoader
import java.sql.DriverManager

class ConfigurationDefaultsTest {
    @Test
    fun `new databases enable HTML removal and upgrades preserve existing settings`() {
        val connection = DriverManager.getConnection("jdbc:sqlite::memory:")
        val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
        Liquibase("db/changelog/db.changelog-master.yaml", SpringResourceAccessor(DefaultResourceLoader()), database).use { liquibase ->
            liquibase.update(Contexts(), LabelExpression())

            fun value(): String {
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT value FROM config WHERE key = 'trainer-road.remove-html-tags'").use {
                        assertEquals(true, it.next())
                        return it.getString(1)
                    }
                }
            }

            assertEquals("true", value())
            val changeSet = liquibase.databaseChangeLog.changeSets.single {
                it.filePath.endsWith("0006-add-remove-html-checkbox.yaml")
            }
            val valueColumn = (changeSet.changes.single() as InsertDataChange).columns.single { it.name == "value" }
            valueColumn.value = "false"
            changeSet.clearCheckSum()
            val oldV8Checksum = changeSet.generateCheckSum(ChecksumVersion.V8).toString()
            valueColumn.value = "true"
            changeSet.clearCheckSum()
            for ((checksum, savedValue) in listOf(
                "9:ebe4c43cc3ea475e9eca51b7e7122119" to "false",
                "9:ebe4c43cc3ea475e9eca51b7e7122119" to "true",
                oldV8Checksum to "false",
            )) {
                connection.createStatement().use { statement ->
                    statement.executeUpdate("UPDATE config SET value = '$savedValue' WHERE key = 'trainer-road.remove-html-tags'")
                    statement.executeUpdate(
                        "UPDATE DATABASECHANGELOG SET MD5SUM = '$checksum' " +
                            "WHERE FILENAME LIKE '%0006-add-remove-html-checkbox.yaml'"
                    )
                }
                liquibase.update(Contexts(), LabelExpression())
                assertEquals(savedValue, value())
            }
        }
    }
}
