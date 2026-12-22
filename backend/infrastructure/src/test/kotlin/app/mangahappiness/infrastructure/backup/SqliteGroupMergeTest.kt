package app.mangahappiness.infrastructure.backup

import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.infrastructure.backup.sqlite.BackupTablePlan
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.backup.sqlite.SqliteGroupMerge
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** Replacing the groups of a backup by stable identity, keeping the others and the restorer's account. */
@WithPersistence
class SqliteGroupMergeTest {
    @TempDir lateinit var directory: Path

    private val ana = "00000000-0000-4000-8000-000000000001"
    private val caio = "00000000-0000-4000-8000-000000000003"

    private val live: Path by lazy {
        PersistenceFixture(directory.resolve("business.sqlite"), listOf(BusinessPersistence.MIGRATIONS, "classpath:db/backup-fixture"))
        directory.resolve("business.sqlite")
    }

    /** A consistent copy of the live database at [name], changed by the test migrations at [location]. */
    private fun copy(
        name: String,
        location: String? = null,
    ): Path {
        val target = directory.resolve(name)
        SqliteBackupDatabase.open(live).use { SqliteBackupDatabase.vacuumInto(it, target) }
        if (location != null) {
            Flyway
                .configure()
                .dataSource("jdbc:sqlite:${target.toAbsolutePath()}", null, null)
                .locations(location)
                .validateOnMigrate(false)
                .load()
                .migrate()
        }
        return target
    }

    /** Merges [groups] of [backup] into a fresh copy of the live database and returns that copy. */
    private fun merge(
        backup: Path,
        groups: Set<BackupGroup>,
        account: SqliteGroupMerge.Account? = null,
    ): Path {
        val result = copy("result-${System.nanoTime()}.sqlite")
        SqliteGroupMerge.merge(result, backup, groups, account)
        return result
    }

    private fun column(
        path: Path,
        table: String,
        column: String,
    ): List<String?> = SqliteBackupDatabase.rows(path, table, listOf(column)).map { it[0] }

    @Test
    fun `every table referenced by id or from another group has a unique stable key`() {
        SqliteBackupDatabase.open(live).use { connection ->
            val merge = SqliteGroupMerge(connection)
            for (key in merge.foreignKeys().values.flatten()) {
                val parentGroup = BackupTablePlan.groupOf(key.parent) ?: continue
                if (key.table == key.parent) continue
                if (key.parentColumns == listOf("id")) {
                    assertTrue(
                        BackupTablePlan.keyOf(key.parent) != null,
                        "${key.table} references ${key.parent} by id without a stable key",
                    )
                }
                if (BackupTablePlan.groupOf(key.table) != parentGroup) {
                    assertTrue(
                        BackupTablePlan.keyOf(key.parent) != null,
                        "${key.table} depends on ${key.parent} of another group, which needs a stable key",
                    )
                }
            }
            BackupTablePlan.tables.keys.forEach { table ->
                val key = BackupTablePlan.keyOf(table) ?: return@forEach
                assertTrue(merge.hasUniqueIndex(table, key), "the key of $table has no unique index")
            }
        }
    }

    @Test
    fun `restoring users without reading removes only the progress of the accounts that leave`() {
        val result = merge(copy("backup.sqlite", "classpath:db/merge-users"), setOf(BackupGroup.USERS))
        val users = SqliteBackupDatabase.rows(result, "users", listOf("public_id", "id", "language")).associateBy { it[0] }
        assertEquals(setOf(ana, caio), users.keys, "bia left and caio arrived")
        assertEquals(listOf("1", "en-us"), listOf(users.getValue(ana)[1], users.getValue(ana)[2]), "a matching account keeps its id")
        // Personal data and sessions of the account that left go with it; the rest stays.
        assertEquals(listOf("1"), column(result, "user_library_entries", "user_id").distinct())
        assertEquals(listOf("1"), column(result, "chapter_progress", "user_id"))
        assertEquals(listOf("1"), column(result, "user_sessions", "user_id"))
        assertEquals(listOf("wh-1"), column(result, "webhooks", "webhook_id"))
    }

    @Test
    fun `restoring the library removes the personal links of the works that leave and keeps the others`() {
        val result = merge(copy("backup.sqlite", "classpath:db/merge-library"), setOf(BackupGroup.SERVER_LIBRARY))
        assertEquals(listOf("lib-a", "lib-c"), column(result, "server_library_entries", "library_id").sortedBy { it })
        assertEquals(listOf("lib-a", "lib-a"), column(result, "user_library_entries", "library_id"))
        assertEquals(listOf("lib-a"), column(result, "server_library_covers", "library_id"), "kept works keep their covers")
        assertEquals(
            listOf(listOf("lib-a", "ch-1")),
            SqliteBackupDatabase.rows(result, "server_library_chapter_thumbnails", listOf("library_id", "chapter_id")),
            "only chapters the restored lists keep keep their thumbnails",
        )
        assertEquals(listOf("lib-a"), column(result, "jobs", "library_id"))
        assertEquals(1, column(result, "chapter_progress", "id").size, "reading progress is not in the file")
    }

    @Test
    fun `partial reading backup restores history only for works in the destination`() {
        val fixture = PersistenceFixture(live, listOf(BusinessPersistence.MIGRATIONS, "classpath:db/backup-fixture"))
        val groups = setOf(BackupGroup.USERS, BackupGroup.READING)
        val backup = directory.resolve("reading.sqlite")
        fixture.persistence.backupSnapshots.snapshot(backup, groups)
        val result = copy("target.sqlite", "classpath:db/merge-library")
        SqliteGroupMerge.merge(result, backup, groups, null)
        assertEquals(
            listOf(listOf("1", "lib-a", "ch-1", "100")),
            SqliteBackupDatabase.rows(result, "reading_history", listOf("user_id", "library_id", "chapter_id", "read_at")),
        )
    }

    @Test
    fun `numeric references follow the stable identity of the row they point at`() {
        val result = merge(copy("backup.sqlite", "classpath:db/merge-renumber"), setOf(BackupGroup.USERS, BackupGroup.READING))
        assertEquals(
            listOf("1"),
            SqliteBackupDatabase.rows(result, "users", listOf("public_id", "id")).filter { it[0] == ana }.map { it[1] },
        )
        assertEquals(
            listOf(listOf("1", "unread")),
            SqliteBackupDatabase.rows(result, "chapter_progress", listOf("user_id", "state")),
        )
        assertEquals(listOf("1"), column(result, "reader_work_preferences", "user_id"))
        assertEquals(listOf("1", "2"), column(result, "user_library_entries", "user_id").distinct().sortedBy { it })
    }

    @Test
    fun `the restorer keeps their own account and the account groups they choose`() {
        val backup = copy("backup.sqlite", "classpath:db/merge-without-ana")
        val groups = setOf(BackupGroup.USERS, BackupGroup.READING, BackupGroup.READING_API_KEYS)
        val keepingReading = merge(backup, groups, SqliteGroupMerge.Account(ana, setOf(BackupGroup.READING)))
        assertEquals(listOf("ana", "bia"), column(keepingReading, "users", "username").sortedBy { it })
        assertEquals(listOf("1"), column(keepingReading, "chapter_progress", "user_id"))
        assertTrue("1" in column(keepingReading, "user_sessions", "user_id"), "the session stays")
        assertEquals(emptyList<String>(), column(keepingReading, "reading_api_keys", "key_id"), "API keys were not kept")

        val withoutReading = merge(backup, groups, SqliteGroupMerge.Account(ana, emptySet()))
        assertEquals(listOf("ana", "bia"), column(withoutReading, "users", "username").sortedBy { it })
        assertEquals(emptyList<String>(), column(withoutReading, "chapter_progress", "user_id"))

        val withoutAccount = merge(backup, groups)
        assertEquals(listOf("bia"), column(withoutAccount, "users", "username"))
        assertTrue("1" !in column(withoutAccount, "user_sessions", "user_id"))
    }
}
