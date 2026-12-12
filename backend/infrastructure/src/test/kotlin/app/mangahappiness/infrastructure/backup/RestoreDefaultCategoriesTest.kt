package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.RestoreImpact
import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.backup.sqlite.SqliteGroupMerge
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * Default categories across a restore: the default groups of the file replace the current defaults,
 * and a file with a library's categories but without its default group keeps the current defaults by
 * category name, dropping (and listing) the ones without a match.
 */
@WithPersistence
class RestoreDefaultCategoriesTest {
    @TempDir lateinit var directory: Path

    private val ana = "00000000-0000-4000-8000-000000000001"

    private val hasher = Argon2PasswordHasher()

    private val fixture: PersistenceFixture by lazy {
        PersistenceFixture(directory.resolve("business.sqlite"), listOf(BusinessPersistence.MIGRATIONS, "classpath:db/backup-fixture"))
    }

    private val archives by lazy { fixture.persistence.backupArchives(directory.resolve("backups"), hasher, "test") }

    /** The live database, created with the fixture. */
    private val live: Path get() = fixture.let { directory.resolve("business.sqlite") }

    /** Takes a backup of [groups], then changes the live database with the test migrations at [location]. */
    private fun backup(
        groups: Set<BackupGroup>,
        location: String,
    ): String =
        archives.create(groups, BackupOrigin.MANUAL, null).id.also {
            Flyway
                .configure()
                .dataSource("jdbc:sqlite:${live.toAbsolutePath()}", null, null)
                .locations(location)
                .validateOnMigrate(false)
                .load()
                .migrate()
        }

    /** Restores the backup [id] of [groups]; returns the impact shown at the confirmation, the report and the prepared database. */
    private fun restore(
        id: String,
        groups: Set<BackupGroup>,
    ): Triple<RestoreImpact, RestoreReport, Path> {
        val workspace =
            fixture.persistence.restoreWorkspace(
                directory.resolve("restore"),
                directory.resolve("downloads"),
                LocalChapterImportFiles(directory.resolve("downloads/staging/imports")),
                hasher,
            )
        workspace.begin("session", keepDownloads = false, createdAt = 1)
        checkNotNull(archives.open(id)).input.use { workspace.receive(it, Long.MAX_VALUE) }
        val prepared = workspace.prepare(null, ana)
        val ids = groups.mapTo(mutableSetOf()) { it.id }
        val impact = workspace.impact(ids, RestoreOptions(), null)
        val report =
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
                    groups = ids,
                    options = RestoreOptions(),
                    downloads = false,
                    listedSources = prepared.sources.map { it.sourceId },
                ),
            )
        return Triple(impact, report, directory.resolve("restore").resolve(RestoreSwap.INCOMING))
    }

    private fun rows(
        path: Path,
        table: String,
        vararg columns: String,
    ): List<List<String?>> = SqliteBackupDatabase.rows(path, table, columns.toList()).sortedBy { it.joinToString() }

    @Test
    fun `the default groups of the file replace the defaults and are not applied to restored works or links`() {
        val groups =
            setOf(
                BackupGroup.SERVER_LIBRARY,
                BackupGroup.SERVER_DEFAULT_CATEGORIES,
                BackupGroup.USERS,
                BackupGroup.PERSONAL_LIBRARIES,
                BackupGroup.PERSONAL_DEFAULT_CATEGORIES,
            )
        val id = backup(groups, "classpath:db/restore-defaults-changed")
        val (impact, report, restored) = restore(id, groups)

        assertEquals(listOf(listOf("cat-1")), rows(restored, "server_default_categories", "category_id"))
        assertEquals(
            listOf(listOf("1", "uc-ana"), listOf("2", "uc-bia")),
            rows(restored, "user_default_categories", "user_id", "category_id"),
        )
        // The restored works and links keep exactly the categories of the file.
        assertEquals(listOf(listOf("lib-a", "cat-1")), rows(restored, "server_library_entry_categories", "library_id", "category_id"))
        assertEquals(
            listOf(listOf("1", "lib-a", "uc-ana"), listOf("2", "lib-b", "uc-bia")),
            rows(restored, "user_library_entry_categories", "user_id", "library_id", "category_id"),
        )
        // Nothing is remapped or dropped when the file has the default groups.
        assertEquals(emptyList<String>(), impact.serverDefaultsDiscarded + impact.personalDefaultsDiscarded)
        assertEquals(emptyList<String>(), report.serverDefaultsDiscarded + report.personalDefaultsDiscarded)
    }

    @Test
    fun `server defaults are kept by name, dropped without a match, and personal defaults stay without the personal group`() {
        val id = backup(setOf(BackupGroup.SERVER_LIBRARY), "classpath:db/restore-defaults-server")
        val (impact, report, restored) = restore(id, setOf(BackupGroup.SERVER_LIBRARY))

        // "SEMANAIS" (cat-9) now points at the file's "Semanais" (cat-1); "Pausado" has no category in the result.
        assertEquals(listOf(listOf("cat-1")), rows(restored, "server_default_categories", "category_id"))
        assertEquals(listOf("Pausado"), impact.serverDefaultsDiscarded, "the confirmation warns before applying")
        assertEquals(listOf("Pausado"), report.serverDefaultsDiscarded)
        // A file without the personal libraries leaves the personal defaults as they were.
        assertEquals(
            listOf(listOf("1", "uc-ana"), listOf("2", "uc-bia")),
            rows(restored, "user_default_categories", "user_id", "category_id"),
        )
        assertEquals(emptyList<String>(), report.personalDefaultsDiscarded)
    }

    @Test
    fun `personal defaults are kept by name within each account`() {
        val groups = setOf(BackupGroup.SERVER_LIBRARY, BackupGroup.USERS, BackupGroup.PERSONAL_LIBRARIES)
        val id = backup(groups, "classpath:db/restore-defaults-personal")
        val (impact, report, restored) = restore(id, groups)

        // ana's "FAVORITAS" becomes the file's "Favoritas" of ana; bia keeps "Depois" and loses "Lixo".
        assertEquals(
            listOf(listOf("1", "uc-ana"), listOf("2", "uc-bia")),
            rows(restored, "user_default_categories", "user_id", "category_id"),
        )
        assertEquals(listOf("bia: Lixo"), impact.personalDefaultsDiscarded)
        assertEquals(listOf("bia: Lixo"), report.personalDefaultsDiscarded)
        // The server defaults keep their category, which the file still has.
        assertEquals(listOf(listOf("cat-1")), rows(restored, "server_default_categories", "category_id"))
        assertEquals(emptyList<String>(), report.serverDefaultsDiscarded)
    }

    @Test
    fun `the restorer keeps their own personal defaults when the file lacks their account`() {
        val backup = directory.resolve("backup.sqlite")
        SqliteBackupDatabase.open(live).use { SqliteBackupDatabase.vacuumInto(it, backup) }
        Flyway
            .configure()
            .dataSource("jdbc:sqlite:${backup.toAbsolutePath()}", null, null)
            .locations("classpath:db/merge-without-ana")
            .validateOnMigrate(false)
            .load()
            .migrate()
        val result = directory.resolve("result.sqlite")
        SqliteBackupDatabase.open(live).use { SqliteBackupDatabase.vacuumInto(it, result) }
        val groups =
            setOf(
                BackupGroup.SERVER_LIBRARY,
                BackupGroup.USERS,
                BackupGroup.PERSONAL_LIBRARIES,
                BackupGroup.PERSONAL_DEFAULT_CATEGORIES,
            )
        SqliteGroupMerge.merge(
            result,
            backup,
            groups,
            SqliteGroupMerge.Account(ana, setOf(BackupGroup.PERSONAL_LIBRARIES, BackupGroup.PERSONAL_DEFAULT_CATEGORIES)),
        )
        assertEquals(
            listOf(listOf("1", "uc-ana"), listOf("2", "uc-bia")),
            rows(result, "user_default_categories", "user_id", "category_id"),
        )
    }
}
