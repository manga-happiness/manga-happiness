package app.mangahappiness.infrastructure.storage.exposed

import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WebhooksTable
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class SchemaMappingValidatorTest {
    @TempDir lateinit var directory: Path

    private fun migrated(): Pair<Path, Database> {
        val file = directory.resolve("business.sqlite")
        val url = "jdbc:sqlite:${file.toUri()}?foreign_keys=on"
        Flyway
            .configure()
            .dataSource(url, null, null)
            .locations("classpath:db/migration")
            .load()
            .migrate()
        return file to Database.connect(url)
    }

    /** The real tables, with the other business tables, so only the intended difference remains. */
    private fun allBut(
        replaced: Table,
        replacement: Table,
    ) = BusinessTables.all.map { if (it === replaced) replacement else it }

    @Test
    fun `every business table matches the baseline schema`() {
        val (_, database) = migrated()
        assertEquals(emptyList<String>(), SchemaMappingValidator(database).differences(BusinessTables.all))
    }

    @Test
    fun `a mapped column the schema lacks is reported with its table`() {
        val (file, database) = migrated()
        val before = Files.readAllBytes(file)
        val failure =
            assertThrows<SchemaMappingException> {
                SchemaMappingValidator(database).validate(allBut(WebhooksTable, WebhooksWithExtraColumn))
            }
        assertEquals(listOf("missing column webhooks.secret_note: mapped but not in the schema"), failure.differences)
        assertTrue(before.contentEquals(Files.readAllBytes(file)), "the schema must stay unchanged")
    }

    @Test
    fun `a different type or nullability is reported without correction`() {
        val (_, database) = migrated()
        val failure =
            assertThrows<SchemaMappingException> {
                SchemaMappingValidator(database).validate(allBut(WebhooksTable, WebhooksWithWrongColumns))
            }
        assertEquals(
            listOf(
                "column webhooks.enabled has type INTEGER, mapped as TEXT",
                "column webhooks.body_template is nullable, mapped as not null",
            ),
            failure.differences,
        )
        // Nothing was altered: the real mapping still matches.
        assertEquals(emptyList<String>(), SchemaMappingValidator(database).differences(BusinessTables.all))
    }

    @Test
    fun `missing tables, unmapped tables, indexes and foreign keys are reported`() {
        val (_, database) = migrated()
        val differences =
            SchemaMappingValidator(database).differences(
                BusinessTables.all.filterNot { it === UsersTable } + UsersWithoutIndexes + Phantom,
            )
        assertTrue("table phantom is mapped but does not exist" in differences, differences.toString())
        assertTrue("index users_username_key on users exists but is not mapped" in differences, differences.toString())
        assertTrue("table users has a unique constraint on [public_id] that is not mapped" in differences, differences.toString())
        val unmapped = SchemaMappingValidator(database).differences(BusinessTables.all.filterNot { it === WebhooksTable })
        assertTrue("table webhooks exists but is not mapped" in unmapped, unmapped.toString())
    }

    private object WebhooksWithExtraColumn : Table("webhooks") {
        val id = integer("id").autoIncrement()
        val webhookId = text("webhook_id")
        val userId = text("user_id").references(UsersTable.publicId, onDelete = org.jetbrains.exposed.v1.core.ReferenceOption.CASCADE)
        val name = text("name")
        val enabled = integer("enabled")
        val method = text("method")
        val urlTemplate = text("url_template")
        val bodyTemplate = text("body_template").nullable()
        val createdAt = long("created_at")
        val updatedAt = long("updated_at")
        val secretNote = text("secret_note")
        override val primaryKey = PrimaryKey(id)

        init {
            uniqueIndex(webhookId)
            index("webhooks_user", false, userId)
        }
    }

    private object WebhooksWithWrongColumns : Table("webhooks") {
        val id = integer("id").autoIncrement()
        val webhookId = text("webhook_id")
        val userId = text("user_id").references(UsersTable.publicId, onDelete = org.jetbrains.exposed.v1.core.ReferenceOption.CASCADE)
        val name = text("name")
        val enabled = text("enabled")
        val method = text("method")
        val urlTemplate = text("url_template")
        val bodyTemplate = text("body_template")
        val createdAt = long("created_at")
        val updatedAt = long("updated_at")
        override val primaryKey = PrimaryKey(id)

        init {
            uniqueIndex(webhookId)
            index("webhooks_user", false, userId)
        }
    }

    private object UsersWithoutIndexes : Table("users") {
        val id = integer("id").autoIncrement()
        val publicId = text("public_id")
        val username = text("username")
        val passwordHash = text("password_hash")
        val role = text("role")
        val disabled = integer("disabled")
        val language = text("language")
        val createdAt = long("created_at")
        val updatedAt = long("updated_at")
        val passwordChangedAt = long("password_changed_at")
        override val primaryKey = PrimaryKey(id)
    }

    private object Phantom : Table("phantom") {
        val id = integer("id").autoIncrement()
        override val primaryKey = PrimaryKey(id)
    }
}
