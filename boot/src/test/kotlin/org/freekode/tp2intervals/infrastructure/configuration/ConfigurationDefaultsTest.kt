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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.core.io.DefaultResourceLoader
import java.sql.DriverManager

class ConfigurationDefaultsTest {
    @Test
    fun `default branch and existing copy once databases upgrade without losing data`() {
        val connection = DriverManager.getConnection("jdbc:sqlite::memory:")
        val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
        Liquibase("db/changelog/db.changelog-master.yaml", SpringResourceAccessor(DefaultResourceLoader()), database).use { liquibase ->
            liquibase.update(9, Contexts(), LabelExpression())
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = 'copy_once_records'").use {
                    assertTrue(it.next())
                    assertEquals(0, it.getInt(1))
                }
                statement.executeUpdate("UPDATE config SET value = 'false' WHERE key = 'trainer-road.remove-html-tags'")
            }
            if (!connection.autoCommit) connection.commit()

            liquibase.update(5, Contexts(), LabelExpression())
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    "INSERT INTO copy_once_records (source_platform, source_account, source_id, target_platform, target_account, state, target_id, source_date, note_state, note_id, note_date, note_description) " +
                        "VALUES ('TRAINING_PEAKS', 'source', '101', 'INTERVALS', 'target', 'CONFIRMED', '201', '2026-12-08', 'CONFIRMED', '301', '2026-12-09', 'existing note')"
                )
            }
            if (!connection.autoCommit) connection.commit()

            liquibase.update(Contexts(), LabelExpression())
            liquibase.update(Contexts(), LabelExpression())
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT source_date, note_state, note_id, note_date, note_description, last_source_date, note_previous_source_date FROM copy_once_records").use {
                    assertTrue(it.next())
                    assertEquals("2026-12-08", it.getString("source_date"))
                    assertEquals("CONFIRMED", it.getString("note_state"))
                    assertEquals("301", it.getString("note_id"))
                    assertEquals("2026-12-09", it.getString("note_date"))
                    assertEquals("existing note", it.getString("note_description"))
                    assertNull(it.getString("last_source_date"))
                    assertNull(it.getString("note_previous_source_date"))
                    assertEquals(false, it.next())
                }
                statement.executeQuery("SELECT value FROM config WHERE key = 'trainer-road.remove-html-tags'").use {
                    assertTrue(it.next())
                    assertEquals("false", it.getString(1))
                }
            }
        }
    }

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
