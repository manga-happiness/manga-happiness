package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.ChapterMaintenanceStartResult
import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.stores.ChapterMaintenanceStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceState
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceTask
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** Maintenance runs of every kind are execution state: never in a backup, never created or resumed by a restore. */
@WithPersistence
class ChapterMaintenanceBackupTest {
    @TempDir lateinit var directory: Path

    private val tables = listOf("chapter_maintenance_runs", "chapter_maintenance_run_categories", "chapter_maintenance_items")

    @Test
    fun `Backup during a conversion - the file holds no run and restoring it starts none`() {
        val hasher = Argon2PasswordHasher()
        val fixture =
            PersistenceFixture(directory.resolve("business.sqlite"), listOf(BusinessPersistence.MIGRATIONS, "classpath:db/backup-fixture"))
        val store = fixture.bean<ChapterMaintenanceStore>()
        // A finished image conversion and a container conversion in progress: neither reaches the backup.
        val images = store.start("run-0", ChapterMaintenanceTask.ImageFormat(ImageEncoding.Webp(70)), emptySet(), null, 4)
        store.finish((images as ChapterMaintenanceStartResult.Started).run.id, ChapterMaintenanceState.COMPLETED, 4)
        val started = store.start("run-1", ChapterMaintenanceTask.Container(OutputFormat.CBZ), setOf("cat-1"), null, 5)
        val run = (started as ChapterMaintenanceStartResult.Started).run
        assertTrue(run.total > 0, "the fixture's downloaded chapter is in the run")
        assertEquals(1, store.items(run.id).size)

        // What a backup file carries, for every group and for a partial one.
        for (groups in listOf(BackupGroup.entries.toSet(), setOf(BackupGroup.SETTINGS, BackupGroup.DOWNLOAD_RECORDS))) {
            val snapshot = directory.resolve("snapshot-${groups.size}.sqlite")
            fixture.persistence.backupSnapshots.snapshot(snapshot, groups)
            val counts = SqliteBackupDatabase.rowCounts(snapshot)
            tables.forEach { assertEquals(0L, counts.getValue(it), "$it in a backup of $groups") }
        }

        val archives = fixture.persistence.backupArchives(directory.resolve("backups"), hasher, "test")
        val backup = archives.create(setOf(BackupGroup.SETTINGS), BackupOrigin.MANUAL, null)
        // Before a restore is applied, the server cancels the running maintenance (see BackgroundWork.stopForRestore).
        store.requestCancel()
        store.finish(run.id, ChapterMaintenanceState.CANCELLED, 6)

        val workspace =
            fixture.persistence.restoreWorkspace(
                directory.resolve("restore"),
                directory.resolve("downloads"),
                LocalChapterImportFiles(directory.resolve("downloads/staging/imports")),
                hasher,
            )
        workspace.begin("session", keepDownloads = false, createdAt = 1)
        checkNotNull(archives.open(backup.id)).input.use { workspace.receive(it, Long.MAX_VALUE) }
        val prepared = workspace.prepare(null, "00000000-0000-4000-8000-000000000001")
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
                groups = setOf(BackupGroup.SETTINGS.id),
                options = RestoreOptions(),
                downloads = false,
                listedSources = emptyList(),
            ),
        )
        // The restored database (swapped in at the next start) has no run to resume.
        val restored = directory.resolve("restore").resolve(RestoreSwap.INCOMING)
        val states = SqliteBackupDatabase.rows(restored, "chapter_maintenance_runs", listOf("state")).map { it.single() }
        assertTrue(states.none { it == "RUNNING" || it == "CANCELLING" }, "states $states")
    }
}
