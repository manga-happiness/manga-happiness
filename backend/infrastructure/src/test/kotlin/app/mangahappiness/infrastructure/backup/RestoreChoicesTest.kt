package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.RepositoryHeader
import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.stores.TrackerClientStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.infrastructure.backup.sqlite.BackupSecretColumns
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.distribution.RepositoryHeaderRecords
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** The restorer's choices for a file without "Segredos internos" and for sources the backup does not list. */
@WithPersistence
class RestoreChoicesTest {
    @TempDir lateinit var directory: Path

    private val ana = "00000000-0000-4000-8000-000000000001"

    private val hasher = Argon2PasswordHasher()

    private val fixture: PersistenceFixture by lazy {
        PersistenceFixture(
            directory.resolve("business.sqlite"),
            listOf(BusinessPersistence.MIGRATIONS, "classpath:db/backup-fixture"),
        ).also {
            it.bean<TrackerClientStore>().save("myanimelist", "client-id", "client-secret", keepSecret = false)
            it.bean<RepositoryHeaderRecords>().replace(
                "https://repo.example/index.json",
                listOf(RepositoryHeader("Authorization", "Bearer repo")),
            )
        }
    }

    private val archives by lazy { fixture.persistence.backupArchives(directory.resolve("backups"), hasher, "test") }

    /** One backup of the settings and sources, taken before a source the file does not list is installed. */
    private val backup by lazy {
        archives.create(setOf(BackupGroup.SETTINGS, BackupGroup.SOURCES), BackupOrigin.MANUAL, null).also {
            Flyway
                .configure()
                .dataSource("jdbc:sqlite:${directory.resolve("business.sqlite").toAbsolutePath()}", null, null)
                .locations("classpath:db/restore-choices")
                .validateOnMigrate(false)
                .load()
                .migrate()
        }
    }

    /** Restores [backup] into the work folder [name] with [options] and returns the database it prepared. */
    private fun restore(
        name: String,
        options: RestoreOptions,
    ): Path {
        val workspace =
            fixture.persistence.restoreWorkspace(
                directory.resolve("restore-$name"),
                directory.resolve("downloads"),
                LocalChapterImportFiles(directory.resolve("downloads/staging/imports")),
                hasher,
            )
        workspace.begin("session-$name", keepDownloads = false, createdAt = 1)
        checkNotNull(archives.open(backup.id)).input.use { workspace.receive(it, Long.MAX_VALUE) }
        val prepared = workspace.prepare(null, ana)
        workspace.apply(
            RestorePlan(
                works = prepared.works,
                installedSources = emptyList(),
                keepDownloads = false,
                linked = emptyList(),
                adopted = emptyList(),
                reassigned = emptyList(),
                deletions = emptyList(),
                report = RestoreReport(1, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), 0, 0, emptyList()),
                groups = setOf("settings", "sources"),
                options = options,
                downloads = false,
                listedSources = prepared.sources.map { it.sourceId },
            ),
        )
        return directory.resolve("restore-$name").resolve(RestoreSwap.INCOMING)
    }

    @Test
    fun `without secrets in the file the current ones go by default and stay when kept`() {
        val deleted = restore("delete", RestoreOptions())
        assertEquals(emptyList<List<String?>>(), SqliteBackupDatabase.rows(deleted, "tracker_clients", listOf("provider")))
        assertEquals(emptyList<List<String?>>(), SqliteBackupDatabase.rows(deleted, "repository_headers", listOf("url")))

        val kept = restore("keep", RestoreOptions(keepSecrets = true))
        val client = SqliteBackupDatabase.rows(kept, "tracker_clients", listOf("provider", "client_id")).single()
        assertEquals("myanimelist", client[0])
        assertNotEquals(BackupSecretColumns.BLANK, client[1], "the current secret stays")
        assertEquals(1, SqliteBackupDatabase.rows(kept, "repository_headers", listOf("url")).size)
    }

    @Test
    fun `sources the backup does not list stay installed unless the restorer uninstalls them`() {
        val kept = restore("keep", RestoreOptions())
        assertEquals(
            listOf("pt.extra", "pt.local", "pt.toonlivre"),
            SqliteBackupDatabase.rows(kept, "source_installations", listOf("source_id")).map { it[0] }.sortedBy { it },
        )
        val uninstalled = restore("uninstall", RestoreOptions(uninstallUnlisted = true))
        assertEquals(
            listOf("pt.local", "pt.toonlivre"),
            SqliteBackupDatabase.rows(uninstalled, "source_installations", listOf("source_id")).map { it[0] }.sortedBy { it },
        )
    }

    @Test
    fun `an installation without its origin is linked again to the repository the file restores`() {
        val restored = restore("relink", RestoreOptions())
        val installations =
            SqliteBackupDatabase.rows(restored, "source_installations", listOf("source_id", "repository_id")).associate {
                it[0] to
                    it[1]
            }
        assertEquals("repo-1", installations["pt.toonlivre"])
        assertEquals(null, installations["pt.local"], "a local installation has no repository")
    }
}
