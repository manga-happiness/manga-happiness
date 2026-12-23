package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.CheckAttempt
import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.application.stores.LibraryUpdateErrorStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.domain.models.library.ChapterCheckItem
import app.mangahappiness.domain.models.library.CheckOutcome
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** Works with a failed chapter check are execution state of one server and never travel to another. */
@WithPersistence
class LibraryUpdateErrorBackupTest {
    @TempDir lateinit var directory: Path

    private val ana = "00000000-0000-4000-8000-000000000001"

    private fun server(name: String) =
        PersistenceFixture(
            directory.resolve(name).also { it.toFile().mkdirs() }.resolve("business.sqlite"),
            listOf(BusinessPersistence.MIGRATIONS, "classpath:db/backup-fixture"),
        )

    @Test
    fun `a full backup restored in another server brings the works without their update errors`() {
        val hasher = Argon2PasswordHasher()
        val origin = server("origin")
        val checks = origin.bean<ChapterCheckStore>()
        checks.start("run", DiscoveryOrigin.MANUAL, null, 1)
        checks.record(
            "run",
            ChapterCheckItem("lib-a", "Obra A", "pt.toonlivre", CheckOutcome.FAILED, "TIMEOUT", at = 2),
            CheckAttempt(1, 1),
        )
        assertEquals(1, origin.bean<LibraryUpdateErrorStore>().count())
        val archives = origin.persistence.backupArchives(directory.resolve("backups"), hasher, "test")
        val backup = archives.create(BackupGroup.entries.toSet(), BackupOrigin.MANUAL, null)

        val destination = server("destination")
        val downloads = directory.resolve("downloads")
        val workspace =
            destination.persistence.restoreWorkspace(
                directory.resolve("restore"),
                downloads,
                LocalChapterImportFiles(downloads.resolve("staging/imports")),
                hasher,
            )
        workspace.begin("session", keepDownloads = false, createdAt = 1)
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
                groups = BackupGroup.entries.map { it.id }.toSet(),
                options = RestoreOptions(),
                downloads = false,
                listedSources = emptyList(),
            ),
        )
        val restored = SqliteBackupDatabase.rowCounts(directory.resolve("restore").resolve(RestoreSwap.INCOMING))
        assertEquals(2L, restored["server_library_entries"])
        assertEquals(0L, restored["library_update_errors"])
        assertEquals(0L, restored["chapter_check_runs"])
    }
}
