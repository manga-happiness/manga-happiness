package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestoreOutput
import app.mangahappiness.application.models.RestoreOutputState
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.storage.ChapterOutputRewriter
import app.mangahappiness.infrastructure.storage.DownloadedOutputs
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.LocalChapterOutputReader
import app.mangahappiness.infrastructure.storage.MemoryDownloadedChapterGuard
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A restore registers each kept downloaded chapter with the path and container found on disk, so a
 * backup from before a container conversion brings the converted chapter back; and of two outputs
 * of one downloaded chapter it keeps the one that validates.
 */
@WithPersistence
class RestoreAfterContainerConversionTest {
    @TempDir lateinit var directory: Path

    private val admin = "00000000-0000-4000-8000-000000000001"
    private val hasher = Argon2PasswordHasher()
    private val downloads by lazy { DownloadedOutputs(Files.createDirectories(directory.resolve("downloads"))) }
    private val groups = setOf(BackupGroup.SERVER_LIBRARY, BackupGroup.DOWNLOAD_RECORDS)

    /** A live database with the fixture's server work `work`, whose list has the chapter `listed`. */
    private fun live(): PersistenceFixture {
        val fixture =
            PersistenceFixture(
                directory.resolve("business.sqlite"),
                listOf(BusinessPersistence.MIGRATIONS, "classpath:db/downloaded-chapters"),
            )
        fixture.bean<UserStore>().create(User(admin, Username.parse("admin"), UserRole.ADMIN, false, 1, 1, 1), "hash")
        return fixture
    }

    private fun workspace(fixture: PersistenceFixture) =
        fixture.persistence.restoreWorkspace(
            directory.resolve("restore"),
            downloads.root,
            LocalChapterImportFiles(downloads.root.resolve("staging/imports")),
            hasher,
        )

    /** A backup file of the live database [fixture] as it is now, with [groups]. */
    private fun backup(fixture: PersistenceFixture): Path {
        val snapshot = directory.resolve("snapshot.sqlite")
        fixture.persistence.backupSnapshots.snapshot(snapshot, groups)
        val schema = SqliteBackupDatabase.open(snapshot).use(SqliteBackupDatabase::schemaVersion)!!
        val body = directory.resolve("body.zip")
        ZipOutputStream(Files.newOutputStream(body)).use { zip ->
            zip.putNextEntry(ZipEntry(FileBackupArchives.DATABASE_ENTRY))
            Files.newInputStream(snapshot).use { it.copyTo(zip) }
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(FileBackupArchives.SOURCES_ENTRY))
            zip.write("[]".toByteArray())
            zip.closeEntry()
        }
        val file = directory.resolve("backup${BackupFileFormat.EXTENSION}")
        BackupFileFormat(
            hasher,
        ).write(file, BackupHeader("1.0.0", schema, 1, "MANUAL", groups.map { it.id }, encrypted = false), body, null)
        return file
    }

    private fun linked(id: String) =
        RestoreOutput(id, id, "source", "manga", "listed", null, RestoreOutputState.LINKED, libraryId = "work", targetChapterId = "listed")

    @Test
    fun `Backup taken while chapters were folders - the restored chapter points at the CBZ and is still read`() {
        val fixture = live()
        val store = fixture.bean<DownloadedChapterStore>()
        val identity = mapOf("sourceId" to "source", "mangaId" to "manga", "chapterId" to "listed", "number" to null)
        val folder = downloads.write("converted", chapter = identity)
        val chapter = store.register(DownloadedOutputs.chapter("converted", folder, "listed", libraryId = "work")).chapter
        val file = backup(fixture)

        // After the backup, the chapter is converted to CBZ, as the container conversion does it.
        val rewriter = ChapterOutputRewriter(downloads.root, MemoryDownloadedChapterGuard(), store::downloaded)
        val result =
            rewriter.convertContainer(chapter, OutputFormat.CBZ, { _, _ -> }, { false }) { path, bytes ->
                store.relocated(chapter.id, chapter.relativePath, path, OutputFormat.CBZ, bytes)
            }
        assertEquals("$folder.cbz", result.relativePath)
        assertFalse(downloads.exists(folder))

        val workspace = workspace(fixture)
        workspace.begin("session", keepDownloads = true, createdAt = 1)
        Files.newInputStream(file).use { workspace.receive(it, Long.MAX_VALUE) }
        val prepared = workspace.prepare(null, admin)
        // The backup records the folder.
        assertEquals(
            listOf(listOf("converted", folder, "FOLDER")),
            SqliteBackupDatabase
                .rows(
                    directory.resolve("snapshot.sqlite"),
                    "downloaded_chapters",
                    listOf("download_id", "relative_path", "format"),
                ).filter { it[0] == "converted" },
        )
        workspace.apply(
            RestorePlan(
                works = prepared.works,
                installedSources = emptyList(),
                keepDownloads = true,
                linked = listOf(linked("converted")),
                adopted = emptyList(),
                reassigned = emptyList(),
                deletions = emptyList(),
                report = RestoreReport(1, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), 0, 0, emptyList()),
                groups = groups.mapTo(mutableSetOf()) { it.id },
                options = RestoreOptions(),
                downloads = true,
                listedSources = emptyList(),
            ),
        )

        val restored = directory.resolve("restore").resolve(RestoreSwap.INCOMING)
        val rows =
            SqliteBackupDatabase
                .rows(restored, "downloaded_chapters", listOf("download_id", "relative_path", "format"))
                .filter { it[0] == "converted" }
        assertEquals(listOf(listOf("converted", result.relativePath, "CBZ")), rows)
        val registered = chapter.copy(relativePath = result.relativePath, format = OutputFormat.CBZ)
        assertEquals(1, LocalChapterOutputReader(downloads.root).images(registered)?.size, "the restored chapter is read from the CBZ")
    }

    @Test
    fun `two outputs of one downloaded chapter - the scan keeps the one that validates, whichever container it is`() {
        val fixture = live()
        // A broken folder next to a valid CBZ, and a valid folder next to a broken CBZ.
        downloads.write("twin-a", broken = true)
        val cbz = downloads.write("twin-a", cbz = true)
        val folder = downloads.write("twin-b")
        downloads.write("twin-b", cbz = true, broken = true)
        // Both valid: the folder, first by name, is kept.
        val both = downloads.write("twin-c")
        downloads.write("twin-c", cbz = true)

        val names = workspace(fixture).outputs().associate { it.jobId to it.name }
        assertEquals(cbz.substringAfterLast('/'), names["twin-a"])
        assertEquals(folder.substringAfterLast('/'), names["twin-b"])
        assertEquals(both.substringAfterLast('/'), names["twin-c"])
        assertTrue(names.keys.containsAll(listOf("twin-a", "twin-b", "twin-c")))
    }
}
