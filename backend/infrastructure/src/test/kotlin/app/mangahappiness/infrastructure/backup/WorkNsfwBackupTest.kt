package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.stores.WorkClassificationStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.domain.models.library.WorkNsfw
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

/** The NSFW propagation setting travels with "Configurações do servidor"; work classifications with the server library. */
@WithPersistence
class WorkNsfwBackupTest {
    @TempDir lateinit var directory: Path

    private val ana = "00000000-0000-4000-8000-000000000001"

    @Test
    fun `a settings restore brings the propagation setting back and a library snapshot keeps every classification`() {
        val hasher = Argon2PasswordHasher()
        val fixture =
            PersistenceFixture(directory.resolve("business.sqlite"), listOf(BusinessPersistence.MIGRATIONS, "classpath:db/backup-fixture"))
        val store = fixture.bean<WorkClassificationStore>()
        store.savePropagateSourceNsfw(false)
        val archives = fixture.persistence.backupArchives(directory.resolve("backups"), hasher, "test")
        val backup = archives.create(setOf(BackupGroup.SETTINGS), BackupOrigin.MANUAL, null)
        store.savePropagateSourceNsfw(true)

        val workspace =
            fixture.persistence.restoreWorkspace(
                directory.resolve("restore"),
                directory.resolve("downloads"),
                LocalChapterImportFiles(directory.resolve("downloads/staging/imports")),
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
                groups = setOf(BackupGroup.SETTINGS.id),
                options = RestoreOptions(),
                downloads = false,
                listedSources = emptyList(),
            ),
        )
        val restored = directory.resolve("restore").resolve(RestoreSwap.INCOMING)
        assertEquals(
            listOf(listOf("1", "0")),
            SqliteBackupDatabase.rows(restored, "work_classification_settings", listOf("id", "propagate_source_nsfw")),
        )
        assertEquals(true, store.propagateSourceNsfw(), "the live database keeps its value until the swap")

        // Yes (1) and inherit (NULL) travel as they are with the server library.
        val ids =
            SqliteBackupDatabase
                .rows(directory.resolve("business.sqlite"), "server_library_entries", listOf("library_id"))
                .map { checkNotNull(it.single()) }
        val values = listOf(WorkNsfw.YES, WorkNsfw.INHERIT)
        ids.zip(values).forEach { (id, value) -> check(store.classify(id, WorkNsfw.INHERIT, value) || value == WorkNsfw.INHERIT) }
        val snapshot = directory.resolve("snapshot.sqlite")
        fixture.persistence.backupSnapshots.snapshot(snapshot, setOf(BackupGroup.SERVER_LIBRARY))
        assertEquals(
            ids.zip(values).map { (id, value) -> listOf(id, value.stored?.let { if (it) "1" else "0" }) },
            SqliteBackupDatabase.rows(snapshot, "server_library_entries", listOf("library_id", "nsfw")).filter { it[0] in ids },
        )
    }
}
