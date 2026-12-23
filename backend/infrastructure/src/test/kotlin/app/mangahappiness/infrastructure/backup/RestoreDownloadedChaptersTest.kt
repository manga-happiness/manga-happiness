package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestoreOutput
import app.mangahappiness.application.models.RestoreOutputState
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.models.RestoreWork
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.storage.DownloadedOutputs
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import app.mangahappiness.infrastructure.storage.exposed.adapters.DownloadedChapterRecords
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.jdbc.insert
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A restore brings downloads back as downloaded chapters, at most one per chapter, without creating
 * or changing download jobs, from backups of any schema.
 */
@WithPersistence
class RestoreDownloadedChaptersTest {
    @TempDir lateinit var directory: Path

    private val admin = "00000000-0000-4000-8000-000000000001"
    private val hasher = Argon2PasswordHasher()
    private val locations = listOf(BusinessPersistence.MIGRATIONS, "classpath:db/downloaded-chapters")
    private val downloads by lazy { DownloadedOutputs(Files.createDirectories(directory.resolve("downloads"))) }
    private val repost = "22222222-2222-4222-8222-222222222222"

    private fun live(): PersistenceFixture {
        val fixture = PersistenceFixture(directory.resolve("business.sqlite"), locations)
        fixture.bean<UserStore>().create(User(admin, Username.parse("admin"), UserRole.ADMIN, false, 1, 1, 1), "hash")
        return fixture
    }

    /** A backup file of the database at [database] with [groups], written by a server at [schema]. */
    private fun backup(
        database: Path,
        schema: String,
        groups: Set<BackupGroup>,
    ): Path {
        val body = directory.resolve("body-${database.fileName}.zip")
        ZipOutputStream(Files.newOutputStream(body)).use { zip ->
            zip.putNextEntry(ZipEntry(FileBackupArchives.DATABASE_ENTRY))
            Files.newInputStream(database).use { it.copyTo(zip) }
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(FileBackupArchives.SOURCES_ENTRY))
            zip.write("[]".toByteArray())
            zip.closeEntry()
        }
        val file = directory.resolve("${database.fileName}${BackupFileFormat.EXTENSION}")
        BackupFileFormat(
            hasher,
        ).write(file, BackupHeader("1.0.0", schema, 1, "MANUAL", groups.map { it.id }, encrypted = false), body, null)
        return file
    }

    private fun identity(
        chapterId: String,
        sourceId: String = "source",
        mangaId: String = "manga",
    ) = mapOf("sourceId" to sourceId, "mangaId" to mangaId, "chapterId" to chapterId, "number" to null)

    private fun output(
        id: String,
        state: RestoreOutputState,
        chapterId: String,
        libraryId: String = "work",
    ) = RestoreOutput(id, id, "source", "manga", chapterId, null, state, libraryId = libraryId, targetChapterId = chapterId)

    private fun plan(
        works: List<RestoreWork>,
        groups: Set<BackupGroup>,
        linked: List<RestoreOutput> = emptyList(),
        adopted: List<RestoreOutput> = emptyList(),
        deletions: List<String> = emptyList(),
    ) = RestorePlan(
        works = works,
        installedSources = emptyList(),
        keepDownloads = true,
        linked = linked,
        adopted = adopted,
        reassigned = emptyList(),
        deletions = deletions,
        report = RestoreReport(1, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), 0, 0, emptyList()),
        groups = groups.mapTo(mutableSetOf()) { it.id },
        options = RestoreOptions(),
        downloads = true,
        listedSources = emptyList(),
    )

    private fun workspace(fixture: PersistenceFixture) =
        fixture.persistence.restoreWorkspace(
            directory.resolve("restore"),
            downloads.root,
            LocalChapterImportFiles(downloads.root.resolve("staging/imports")),
            hasher,
        )

    private fun restored(): Path = directory.resolve("restore").resolve(RestoreSwap.INCOMING)

    private fun deletions(): String = Files.readString(directory.resolve("restore").resolve(RestoreSwap.MARKER))

    @Test
    fun `two outputs of one chapter keep the recorded one, and a backup without download records removes a work with downloads`() {
        val fixture = live()
        // The backup has the library as it is now, and no download records.
        val snapshot = directory.resolve("snapshot.sqlite")
        fixture.persistence.backupSnapshots.snapshot(snapshot, setOf(BackupGroup.SERVER_LIBRARY))
        val schema = SqliteBackupDatabase.open(snapshot).use(SqliteBackupDatabase::schemaVersion)!!
        // Since then this server added a work with a downloaded chapter, which the restore removes.
        fixture.write {
            ServerLibraryEntriesTable.insert {
                it[libraryId] = "doomed"
                it[sourceId] = "source"
                it[mangaId] = "doomed"
                it[bindingRevision] = 1
                it[addedAt] = 1
                it[membershipRevision] = "m"
                it[snapshotJson] = "{}"
                it[obtainedAt] = 1
            }
        }
        val store = fixture.bean<DownloadedChapterStore>()
        val doomed = downloads.write("doomed-1", chapter = identity("d1", mangaId = "doomed"))
        store.register(DownloadedOutputs.chapter("doomed-1", doomed, "d1", mangaId = "doomed", libraryId = "doomed"))
        store.register(
            DownloadedOutputs.chapter("kept", downloads.write("kept", chapter = identity("listed")), "listed", libraryId = "work"),
        )
        // An extra output of the same chapter, as another installation or a failed removal leaves one.
        downloads.write("extra", chapter = identity("listed"))
        val file = backup(snapshot, schema, setOf(BackupGroup.SERVER_LIBRARY))

        val workspace = workspace(fixture)
        workspace.begin("session", keepDownloads = true, createdAt = 1)
        Files.newInputStream(file).use { workspace.receive(it, Long.MAX_VALUE) }
        val prepared = workspace.prepare(null, admin)
        workspace.apply(
            plan(
                prepared.works,
                setOf(BackupGroup.SERVER_LIBRARY),
                linked = listOf(output("kept", RestoreOutputState.LINKED, "listed")),
                adopted = listOf(output("extra", RestoreOutputState.ADOPTED, "listed")),
                deletions = listOf("doomed-1"),
            ),
        )
        val rows = SqliteBackupDatabase.rows(restored(), "downloaded_chapters", listOf("download_id", "library_id"))
        assertEquals(listOf(listOf("kept", "work")), rows)
        assertTrue(deletions().contains("chapter-c-extra"))
        assertTrue(deletions().contains("chapter-c-doomed-1"))
        assertTrue(SqliteBackupDatabase.rows(restored(), "server_library_entries", listOf("library_id")).none { it[0] == "doomed" })
    }

    @Test
    fun `two variants of one number in the download folder keep the most recent output`() {
        val fixture = live()
        // The source also lists another version of chapter 1.
        fixture.write {
            ServerLibraryChaptersTable.insert {
                it[libraryId] = "work"
                it[chapterId] = "listed-v2"
                it[chapterJson] =
                    """{"reference":{"sourceId":"source","id":"listed-v2","json":"{}","url":null},"mangaId":"manga","name":"Listed v2","number":"1"}"""
                it[numberCanonical] = "1"
                it[position] = 9
                it[firstSeenAt] = 1
                it[lastSeenAt] = 1
                it[availableAtSource] = 1
                it[chapterKey] = "44444444-4444-4444-8444-444444444444"
            }
        }
        val snapshot = directory.resolve("snapshot.sqlite")
        fixture.persistence.backupSnapshots.snapshot(snapshot, setOf(BackupGroup.SERVER_LIBRARY))
        val schema = SqliteBackupDatabase.open(snapshot).use(SqliteBackupDatabase::schemaVersion)!!
        val older = downloads.root.resolve(downloads.write("older", chapter = identity("listed")))
        val newer = downloads.root.resolve(downloads.write("newer", chapter = identity("listed-v2")))
        Files.setLastModifiedTime(older, FileTime.fromMillis(1_000_000))
        Files.setLastModifiedTime(newer, FileTime.fromMillis(2_000_000))
        val workspace = workspace(fixture)
        workspace.begin("session", keepDownloads = true, createdAt = 1)
        Files.newInputStream(backup(snapshot, schema, setOf(BackupGroup.SERVER_LIBRARY))).use { workspace.receive(it, Long.MAX_VALUE) }
        val prepared = workspace.prepare(null, admin)
        workspace.apply(
            plan(
                prepared.works,
                setOf(BackupGroup.SERVER_LIBRARY),
                adopted =
                    listOf(
                        output("older", RestoreOutputState.ADOPTED, "listed"),
                        output("newer", RestoreOutputState.ADOPTED, "listed-v2"),
                    ),
            ),
        )
        val rows = SqliteBackupDatabase.rows(restored(), "downloaded_chapters", listOf("download_id", "chapter_number"))
        assertEquals(listOf(listOf("newer", "1")), rows)
        assertTrue(deletions().contains("chapter-c-older"))
    }
}
