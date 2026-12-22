package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.RepositoryHeader
import app.mangahappiness.application.models.OutboundProxyEdit
import app.mangahappiness.application.models.ProxyCredentialEdit
import app.mangahappiness.application.models.ProxyCredentials
import app.mangahappiness.application.stores.BackupSettingsStore
import app.mangahappiness.application.stores.OutboundProxyStore
import app.mangahappiness.application.stores.TrackerClientStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.proxies.ProxyCoverage
import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import app.mangahappiness.domain.services.BackupBusinessService
import app.mangahappiness.infrastructure.backup.sqlite.BackupSecretColumns
import app.mangahappiness.infrastructure.backup.sqlite.BackupTablePlan
import app.mangahappiness.infrastructure.backup.sqlite.BackupTableTreatment
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.distribution.RepositoryHeaderRecords
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessTables
import app.mangahappiness.infrastructure.storage.exposed.tables.SourcePreferencesTable
import org.jetbrains.exposed.v1.jdbc.insert
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@WithPersistence
class BackupSnapshotTest {
    @TempDir lateinit var directory: Path

    private val all = BackupGroup.entries.toSet()

    private fun fixture(vararg extra: String): PersistenceFixture {
        val fixture = PersistenceFixture(directory.resolve("business.sqlite"), listOf(BusinessPersistence.MIGRATIONS) + extra)
        fixture.bean<TrackerClientStore>().save("myanimelist", "client-id", "client-secret", keepSecret = false)
        fixture.bean<RepositoryHeaderRecords>().replace(
            "https://repo.example/index.json",
            listOf(RepositoryHeader("Authorization", "Bearer repo")),
        )
        fixture.bean<BackupSettingsStore>().savePassword("senha do backup")
        return fixture
    }

    private fun PersistenceFixture.snapshot(
        groups: Set<BackupGroup>,
        name: String = "copy.sqlite",
    ): Pair<Path, BackupSnapshot> {
        val target = directory.resolve(name)
        return target to persistence.backupSnapshots.snapshot(target, groups)
    }

    @Test
    fun `every table of the schema has a backup treatment and the plan names no missing table`() {
        // The mapping equals the migrated schema (checked at startup), so it lists every table.
        val schema = BusinessTables.all.map { it.tableName } + "flyway_schema_history"
        assertEquals(emptyList<String>(), BackupTablePlan.unclassified(schema), "tables without a backup group")
        assertEquals(emptySet<String>(), BackupTablePlan.tables.keys - schema.toSet(), "renamed or removed tables still in the plan")
        val fixture = PersistenceFixture(directory.resolve("business.sqlite"))
        assertEquals(emptyList<String>(), fixture.persistence.backupSnapshots.unclassifiedTables())
    }

    @Test
    fun `a table without a group fails the coverage`() {
        assertEquals(
            listOf("new_feature_items"),
            BackupTablePlan.unclassified(BusinessTables.all.map { it.tableName } + "new_feature_items"),
        )
    }

    @Test
    fun `a full backup keeps every group and never sessions, covers, installations or runtime state`() {
        val fixture = fixture("classpath:db/backup-fixture")
        val (copy, snapshot) = fixture.snapshot(all)
        val counts = SqliteBackupDatabase.rowCounts(copy)
        assertEquals(3L, SqliteBackupDatabase.rowCounts(directory.resolve("business.sqlite"))["server_library_chapter_thumbnails"])
        BackupTablePlan.tables.filterValues { it == BackupTableTreatment.Excluded }.keys.forEach { table ->
            assertEquals(0L, counts.getValue(table), "$table is never backed up")
        }
        assertEquals(2L, counts["users"])
        assertEquals(2L, counts["server_library_entries"])
        assertEquals(3L, counts["user_library_entries"])
        assertEquals(2L, counts["user_categories"])
        assertEquals(1L, counts["user_library_preferences"])
        assertEquals(1L, counts["server_default_categories"])
        assertEquals(2L, counts["user_default_categories"])
        assertEquals(1L, counts["jobs"])
        assertEquals(1L, counts["downloaded_chapters"])
        assertEquals(1L, counts["webhook_events"])
        assertEquals("900", snapshot.schemaVersion)

        // Each account keeps its own defaults.
        assertEquals(
            listOf(listOf("1", "uc-ana"), listOf("2", "uc-bia")),
            SqliteBackupDatabase.rows(copy, "user_default_categories", listOf("user_id", "category_id")),
        )

        // Each account keeps its own collection and categories.
        assertEquals(
            listOf(listOf("1", "lib-a", "uc-ana"), listOf("2", "lib-b", "uc-bia")),
            SqliteBackupDatabase.rows(copy, "user_library_entry_categories", listOf("user_id", "library_id", "category_id")),
        )

        // Sources only as references; no package content.
        assertEquals(listOf("pt.local", "pt.toonlivre"), snapshot.sources.map { it.sourceId })
        val toonlivre = snapshot.sources.single { it.sourceId == "pt.toonlivre" }
        assertEquals("https://repo.example/index.json", toonlivre.repositoryUrl)
        assertEquals("1.2.0", toonlivre.version)
        assertEquals("sha256-toonlivre", toonlivre.hash)
        assertNull(snapshot.sources.single { it.sourceId == "pt.local" }.repositoryUrl)

        // Secrets decrypted under their labels; the copy keeps none of them.
        val secrets = snapshot.secrets.associate { it.label to it.value }
        assertEquals("client-id", secrets["tracker-client:myanimelist:id"])
        assertEquals("client-secret", secrets["tracker-client:myanimelist:secret"])
        assertEquals("senha do backup", secrets["backup:password"])
        assertTrue(secrets.getValue("repository-headers:https://repo.example/index.json").contains("Bearer repo"))
        assertBlank(copy)
        val bytes = Files.readAllBytes(copy).toString(Charsets.ISO_8859_1)
        listOf("client-secret", "Bearer repo", "toonlivre-package-code.mjs").forEach { assertFalse(it in bytes, it) }
    }

    @Test
    fun `the proxy definition and credential indicator stay in settings while the secret is optional`() {
        val fixture = fixture("classpath:db/backup-fixture")
        val store = fixture.bean<OutboundProxyStore>()
        val credentials = ProxyCredentialEdit.Set(ProxyCredentials("proxy-user", "proxy-password"))
        val entry = OutboundProxyEdit(null, "proxy", true, ProxyEndpoint("proxy.example", 3128), ProxyCoverage.All, credentials)
        assertTrue(store.replaceList(0, listOf(entry)))
        val id =
            store
                .list()
                .proxies
                .single()
                .id
        val (copy, snapshot) = fixture.snapshot(setOf(BackupGroup.SETTINGS))
        assertTrue(snapshot.secrets.isEmpty())
        assertEquals(
            listOf(listOf(id, "proxy.example", "1", null)),
            SqliteBackupDatabase.rows(copy, "outbound_proxies", listOf("stable_key", "host", "credential_expected", "credential")),
        )
        val (_, withSecrets) = fixture.snapshot(setOf(BackupGroup.SETTINGS, BackupGroup.SECRETS), "with-secrets.sqlite")
        val exported = withSecrets.secrets.single { it.label == "outbound_proxies:$id" }.value
        assertTrue("proxy-user" in exported && "proxy-password" in exported)
    }

    @Test
    fun `without the secrets group no value leaves the database`() {
        val fixture = fixture("classpath:db/backup-fixture")
        val (copy, snapshot) = fixture.snapshot(all - BackupGroup.SECRETS)
        assertEquals(emptyList<BackupSecret>(), snapshot.secrets)
        assertBlank(copy)
        assertEquals(1L, SqliteBackupDatabase.rowCounts(copy)["tracker_clients"])
    }

    @Test
    fun `the server library without personal libraries keeps the catalog and drops every personal row`() {
        val fixture = fixture("classpath:db/backup-fixture")
        val (copy, _) = fixture.snapshot(BackupBusinessService.withoutGroup(all, BackupGroup.PERSONAL_LIBRARIES))
        val counts = SqliteBackupDatabase.rowCounts(copy)
        assertEquals(2L, counts["server_library_entries"])
        assertEquals(1L, counts["server_categories"])
        listOf("user_library_entries", "user_categories", "user_library_entry_categories", "user_library_preferences").forEach {
            assertEquals(0L, counts[it], it)
        }
    }

    @Test
    fun `a library without its default group keeps its categories and none of its defaults`() {
        val fixture = fixture("classpath:db/backup-fixture")
        val (copy, _) =
            fixture.snapshot(all - BackupGroup.SERVER_DEFAULT_CATEGORIES - BackupGroup.PERSONAL_DEFAULT_CATEGORIES)
        val counts = SqliteBackupDatabase.rowCounts(copy)
        assertEquals(1L, counts["server_categories"])
        assertEquals(2L, counts["user_categories"])
        assertEquals(0L, counts["server_default_categories"])
        assertEquals(0L, counts["user_default_categories"])
    }

    @Test
    fun `without the server library the dependent rows go and independent groups stay`() {
        val fixture = fixture("classpath:db/backup-fixture")
        val groups = BackupBusinessService.withoutGroup(all, BackupGroup.SERVER_LIBRARY)
        assertFalse(BackupGroup.PERSONAL_LIBRARIES in groups)
        val (copy, _) = fixture.snapshot(groups)
        val counts = SqliteBackupDatabase.rowCounts(copy)
        listOf(
            "mangas",
            "chapters",
            "server_library_entries",
            "server_library_chapters",
            "server_categories",
            "user_library_entries",
        ).forEach {
            assertEquals(0L, counts[it], it)
        }
        // Download records and reading progress are independent; their links to omitted works are removed.
        assertEquals(listOf(listOf("job-1", null)), SqliteBackupDatabase.rows(copy, "jobs", listOf("external_id", "library_id")))
        assertEquals(
            listOf(listOf("job-1", null)),
            SqliteBackupDatabase.rows(copy, "downloaded_chapters", listOf("download_id", "library_id")),
        )
        assertEquals(1L, counts["chapter_progress"])
        assertEquals(
            listOf(listOf("lib-a", "ch-1", "100"), listOf("lib-b", "ch-2", "200")),
            SqliteBackupDatabase.rows(copy, "reading_history", listOf("library_id", "chapter_id", "read_at")).sortedBy { it[0] },
        )
        assertEquals(0L, counts["reader_work_preferences"])
    }

    @Test
    fun `each group is kept exactly when selected`() {
        val fixture = fixture("classpath:db/backup-fixture")
        val selections =
            listOf(all) + all.map { BackupBusinessService.withoutGroup(all, it) } +
                all.filter { it.prerequisites().isEmpty() }.map { setOf(it) }
        selections.forEachIndexed { index, raw ->
            val groups = BackupBusinessService.selection(raw)
            val (copy, snapshot) = fixture.snapshot(groups, "copy-$index.sqlite")
            val counts = SqliteBackupDatabase.rowCounts(copy)
            BackupTablePlan.tables.forEach { (table, treatment) ->
                if (treatment is BackupTableTreatment.Grouped &&
                    treatment.group !in groups
                ) {
                    assertEquals(0L, counts[table], "$table in $groups")
                }
                if (treatment == BackupTableTreatment.Excluded) assertEquals(0L, counts[table], "$table in $groups")
            }
            assertEquals(if (BackupGroup.USERS in groups) 2L else 0L, counts["users"], "users only when selected")
            assertEquals(BackupGroup.SOURCES in groups, snapshot.sources.isNotEmpty())
            if (BackupGroup.SECRETS !in groups) assertEquals(0, snapshot.secrets.size)
            if (BackupGroup.SECRETS in groups && BackupGroup.SETTINGS in groups) assertTrue(snapshot.secrets.isNotEmpty())
        }
    }

    @Test
    fun `a snapshot taken during writes is one consistent instant`() {
        val fixture = fixture()
        val writing = AtomicBoolean(true)
        val written = AtomicInteger()
        // Every transaction adds two rows; a consistent copy always holds an even number.
        val writer =
            thread {
                while (writing.get()) {
                    val n = written.getAndIncrement()
                    fixture.write {
                        repeat(2) { half ->
                            SourcePreferencesTable.insert {
                                it[sourceId] = "concurrent-$n-$half"
                                it[valuesJson] = "{}"
                            }
                        }
                    }
                }
            }
        try {
            repeat(5) { index ->
                val (copy, _) = fixture.snapshot(all, "concurrent-$index.sqlite")
                val rows = SqliteBackupDatabase.rowCounts(copy).getValue("source_preferences")
                assertEquals(0L, rows % 2, "snapshot $index saw $rows rows")
            }
        } finally {
            writing.set(false)
            writer.join()
        }
        assertTrue(written.get() > 0)
    }

    private fun assertBlank(copy: Path) {
        BackupSecretColumns.all.forEach { column ->
            SqliteBackupDatabase.rows(copy, column.table, listOf(column.column)).forEach { (value) ->
                if (column.notNull) {
                    assertEquals(BackupSecretColumns.BLANK, value, "${column.table}.${column.column}")
                } else {
                    assertNull(value, "${column.table}.${column.column}")
                }
            }
        }
    }
}
