package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.BackupFailure
import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.domain.models.backup.BackupRuleViolation
import app.mangahappiness.domain.models.backup.BackupSettings
import app.mangahappiness.domain.models.backup.StoredBackup
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.library.WorkMetadataEdit
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.BackupBusinessService
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import app.mangahappiness.infrastructure.storage.installFixtureSource
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.io.path.name

/** The covers group: what a backup holds, what a restore accepts and swaps, and how it is undone. */
@WithPersistence
class CoverBackupTest {
    @TempDir lateinit var directory: Path
    private val hasher = Argon2PasswordHasher()
    private val format = BackupFileFormat(hasher)
    private val library = setOf(BackupGroup.SERVER_LIBRARY, BackupGroup.USERS)
    private val covers = library + BackupGroup.COVERS

    /** One server: its data folder, its database and its cover files. */
    private inner class Server(
        name: String,
    ) {
        val data: Path = Files.createDirectories(directory.resolve(name))
        var fixture = open()

        fun open() =
            PersistenceFixture(data.resolve("business.sqlite"), listOf(BusinessPersistence.MIGRATIONS, "classpath:db/backup-fixture"))

        val archives by lazy { fixture.persistence.backupArchives(data.resolve("backups"), hasher, "test") }
        val restore: Path get() = data.resolve("restore")
        val coverFolder: Path get() = data.resolve("business.sqlite-covers")

        fun library() = fixture.bean<LibraryRepository>()

        fun store() = fixture.bean<LibraryCoverStore>()

        fun work(
            title: String,
            cover: ByteArray?,
            chosen: Boolean = false,
        ): LibraryEntry {
            fixture.installFixtureSource()
            val manga = Manga(SourceReference("source", title, "{}"), title, "https://example.test/$title.png")
            val entry = library().add(CatalogSnapshot(MangaDetails(manga, emptyList(), "fixture-a"), 1))
            if (cover != null) store().save(entry.libraryId, entry.bindingRevision, "image/png", cover, manga.coverUrl, chosen)
            return entry
        }

        fun bytes(entry: LibraryEntry): ByteArray? = store().cover(entry.libraryId)?.let(store()::open)?.use { it.readAllBytes() }

        fun workspace() =
            fixture.persistence.restoreWorkspace(
                restore,
                data.resolve("downloads"),
                LocalChapterImportFiles(data.resolve("downloads/staging/imports")),
                hasher,
            )

        fun prepare(
            backup: Path,
            password: String? = null,
        ): FileRestoreWorkspace {
            val workspace = workspace()
            workspace.discard()
            workspace.begin("session", keepDownloads = false, createdAt = 1)
            Files.newInputStream(backup).use { workspace.receive(it, Long.MAX_VALUE) }
            prepared = workspace.prepare(password, ADMIN).works
            return workspace
        }

        var prepared = emptyList<app.mangahappiness.application.models.RestoreWork>()

        fun apply(
            workspace: FileRestoreWorkspace,
            groups: Set<BackupGroup>,
        ) {
            workspace.apply(
                RestorePlan(
                    works = prepared,
                    installedSources = emptyList(),
                    keepDownloads = false,
                    linked = emptyList(),
                    adopted = emptyList(),
                    reassigned = emptyList(),
                    deletions = emptyList(),
                    report = RestoreReport(1, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), 0, 0, emptyList()),
                    groups = groups.mapTo(mutableSetOf()) { it.id },
                    options = RestoreOptions(),
                    downloads = false,
                    listedSources = emptyList(),
                ),
            )
        }

        /** The next start: the swap before the database opens. */
        fun restart(step: (String) -> Unit = {}) {
            fixture.persistence.close()
            RestoreSwap.applyPending(restore, data.resolve("business.sqlite"), data.resolve("downloads/library"), coverFolder, step)
            fixture = open()
        }

        fun file(backup: StoredBackup): Path = data.resolve("backups").resolve(backup.id)
    }

    private fun entries(
        file: Path,
        password: String? = null,
    ): List<String> {
        val body = directory.resolve("body-${System.nanoTime()}.zip")
        format.body(file, password, body)
        return ZipFile(body.toFile()).use { zip -> zip.entries().toList().map { it.name } }
    }

    private fun version(file: Path): Int = Files.readAllBytes(file)[8].toInt()

    /** [file] with the entries [change] returns for each cover entry, under an intact envelope. */
    private fun tampered(
        file: Path,
        change: (String, ByteArray) -> List<Pair<String, ByteArray>>,
        header: (BackupHeader) -> BackupHeader = { it },
    ): Path {
        val body = directory.resolve("tamper-${System.nanoTime()}.zip")
        format.body(file, null, body)
        val next = directory.resolve("tampered-${System.nanoTime()}.zip")
        ZipFile(body.toFile()).use { zip ->
            ZipOutputStream(Files.newOutputStream(next)).use { out ->
                for (entry in zip.entries()) {
                    val bytes = zip.getInputStream(entry).use { it.readAllBytes() }
                    val written = if (entry.name.startsWith("covers/")) change(entry.name, bytes) else listOf(entry.name to bytes)
                    written.forEach { (name, content) ->
                        out.putNextEntry(ZipEntry(name))
                        out.write(content)
                        out.closeEntry()
                    }
                }
            }
        }
        return directory
            .resolve(
                "tampered-${System.nanoTime()}.mhbackup",
            ).also { format.write(it, header(format.header(file)), next, null) }
    }

    @Test
    fun `covers are chosen on purpose and need the library`() {
        assertFalse(BackupGroup.COVERS in BackupSettings.DEFAULT_GROUPS)
        assertThrows<BackupRuleViolation> { BackupBusinessService.selection(setOf(BackupGroup.COVERS, BackupGroup.SETTINGS)) }
        assertEquals(
            setOf(BackupGroup.SETTINGS),
            BackupBusinessService.withoutGroup(
                setOf(BackupGroup.SETTINGS, BackupGroup.SERVER_LIBRARY, BackupGroup.COVERS),
                BackupGroup.SERVER_LIBRARY,
            ),
        )
        // A file with every other group still replaces the whole state.
        assertEquals(BackupGroup.entries.size - 1, BackupGroup.COMPLETE.size)
    }

    @Test
    fun `a backup without covers keeps the previous format and one with them has every stored cover`() {
        val server = Server("a")
        val uploaded = server.work("Uploaded", PNG, chosen = true)
        val obtained = server.work("Obtained", PNG + 1)
        val gone = server.work("Gone", PNG + 2)
        val changed = server.work("Changed", PNG + 3)
        Files.delete(server.coverFolder.resolve("${gone.libraryId}.png"))
        Files.write(server.coverFolder.resolve("${changed.libraryId}.png"), PNG + 9)

        val plain = server.file(server.archives.create(library, BackupOrigin.MANUAL, null))
        assertEquals(1, version(plain))
        assertEquals(setOf("business.sqlite", "sources.json"), entries(plain).toSet())

        val full = server.archives.create(covers, BackupOrigin.MANUAL, null)
        assertEquals(2, version(server.file(full)))
        assertTrue(BackupGroup.COVERS in full.groups)
        // A cover missing from the disk, or no longer the one of its row, leaves the backup without stopping it.
        assertEquals(
            setOf("covers/${uploaded.libraryId}.png", "covers/${obtained.libraryId}.png"),
            entries(server.file(full)).filter { it.startsWith("covers/") }.toSet(),
        )
        val sealed = server.file(server.archives.create(covers, BackupOrigin.MANUAL, "senha"))
        assertEquals(2, version(sealed))
        assertTrue("covers/${uploaded.libraryId}.png" in entries(sealed, "senha"))
        assertFalse(String(Files.readAllBytes(sealed), Charsets.ISO_8859_1).contains("covers/"))
        assertTrue(server.archives.coversBytes() > 0)
    }

    @Test
    fun `an unreadable or foreign cover refuses the whole file and changes nothing`() {
        val server = Server("a")
        val entry = server.work("Work", PNG)
        val file = server.file(server.archives.create(covers, BackupOrigin.MANUAL, null))
        val cases =
            mapOf<String, (String, ByteArray) -> List<Pair<String, ByteArray>>>(
                "changed bytes" to { name, bytes -> listOf(name to bytes + 0) },
                "too large" to { name, bytes -> listOf(name to bytes + ByteArray(8 * 1024 * 1024)) },
                "missing" to { _, _ -> emptyList() },
                "without a row" to { name, bytes -> listOf(name to bytes, "covers/mh-other.png" to bytes) },
                "outside the folder" to { _, bytes -> listOf("covers/../../evil.png" to bytes) },
                "another extension" to { name, bytes -> listOf(name.replace(".png", ".svg") to bytes) },
            )
        for ((label, change) in cases) {
            val failure = assertThrows<BackupFailure>(label) { server.prepare(tampered(file, change)) }
            assertEquals(BackupFailure.CORRUPTED, failure.code, label)
            assertFalse(Files.exists(server.restore.resolve("prepared-covers")), label)
        }
        assertFalse(Files.walk(directory).use { list -> list.anyMatch { it.name == "evil.png" } })
        assertArrayEquals(PNG, server.bytes(entry))
        // The groups of the header decide which entries a format version may hold.
        val undeclared = tampered(file, { name, bytes -> listOf(name to bytes) }, { it.copy(groups = it.groups - "covers") })
        assertEquals(BackupFailure.INVALID_FILE, assertThrows<BackupFailure> { server.prepare(undeclared) }.code)
        val bytes = Files.readAllBytes(file)
        for ((version, code) in mapOf(1 to BackupFailure.INVALID_FILE, 3 to BackupFailure.UNSUPPORTED_FORMAT)) {
            val other = directory.resolve("version-$version.mhbackup")
            Files.write(other, bytes.copyOf().also { it[8] = version.toByte() })
            assertEquals(code, assertThrows<BackupFailure> { server.prepare(other) }.code)
        }
    }

    @Test
    fun `a restore replaces the covers on another server and undoing it brings the previous ones back`() {
        val origin = Server("origin")
        val uploaded = origin.work("Uploaded", PNG + 5, chosen = true)
        origin.library().editMetadata(uploaded.libraryId, 1, WorkMetadataEdit("Renamed", null, listOf("Other")))
        val bare = origin.work("Bare", null)
        val backup = origin.file(origin.archives.create(covers, BackupOrigin.MANUAL, "senha"))

        val target = Server("target")
        val previous = target.work("Previous", PNG + 6, chosen = true)
        val workspace = target.prepare(backup, "senha")
        target.apply(workspace, covers)
        assertArrayEquals(PNG + 6, target.bytes(previous), "nothing changes before the next start")
        target.restart()
        assertArrayEquals(PNG + 5, target.bytes(uploaded))
        assertTrue(target.store().cover(uploaded.libraryId)!!.chosen)
        assertNull(target.store().cover(bare.libraryId))
        assertNull(target.library().entryById(previous.libraryId))
        val restored = target.library().entryById(uploaded.libraryId)!!
        assertEquals("Renamed", restored.snapshot.details.manga.title)
        assertEquals("Uploaded", restored.metadata.sourceTitle)
        assertEquals(setOf("Other", "Uploaded"), restored.metadata.alternativeTitles.toSet())

        val undo = target.workspace()
        assertTrue(undo.undoAvailable())
        undo.requestUndo()
        target.restart()
        assertArrayEquals(PNG + 6, target.bytes(previous))
        assertNull(target.library().entryById(uploaded.libraryId))
    }

    @Test
    fun `a work restored in another source keeps what people chose and takes the rest from it`() {
        val origin = Server("origin")
        val edited = origin.work("Edited", PNG + 5, chosen = true)
        origin.library().editMetadata(edited.libraryId, 1, WorkMetadataEdit("My name", "My text", listOf("Mine")))
        val plain = origin.work("Plain", PNG + 6)
        val backup = origin.file(origin.archives.create(covers, BackupOrigin.MANUAL, null))
        val target = Server("target")
        val workspace = target.prepare(backup)
        assertTrue(target.prepared.first { it.libraryId == edited.libraryId }.titleChosen)
        assertEquals("My name", target.prepared.first { it.libraryId == edited.libraryId }.title)
        target.prepared =
            target.prepared.map { work ->
                if (work.libraryId != edited.libraryId && work.libraryId != plain.libraryId) {
                    work
                } else {
                    val reference = SourceReference("other", "new-${work.libraryId}", "{}")
                    val manga = Manga(reference, "New source name", null, "New source text", alternateTitles = listOf("New other name"))
                    work.copy(replacement = MangaDetails(manga, emptyList()))
                }
            }
        target.apply(workspace, covers)
        target.restart()
        val kept = target.library().entryById(edited.libraryId)!!
        assertEquals("other", kept.canonicalSourceId)
        assertEquals("My name", kept.snapshot.details.manga.title)
        assertEquals("My text", kept.snapshot.details.manga.description)
        assertEquals("New source name", kept.metadata.sourceTitle)
        assertEquals(setOf("New source name", "New other name", "Mine", "Edited"), kept.metadata.alternativeTitles.toSet())
        assertArrayEquals(PNG + 5, target.bytes(edited))
        val followed = target.library().entryById(plain.libraryId)!!
        assertEquals("New source name", followed.snapshot.details.manga.title)
        assertEquals("New source text", followed.snapshot.details.manga.description)
        assertEquals(setOf("New other name", "Plain"), followed.metadata.alternativeTitles.toSet())
        // Searches read the columns, which follow the same choice.
        assertEquals(
            "My name",
            target
                .library()
                .candidates()
                .first { it.libraryId == edited.libraryId }
                .title,
        )
    }

    @Test
    fun `a file without covers keeps the current ones of the works that stay`() {
        val server = Server("a")
        val stays = server.work("Stays", PNG, chosen = true)
        val backup = server.file(server.archives.create(library, BackupOrigin.MANUAL, null))
        val later = server.work("Later", PNG + 1)
        val workspace = server.prepare(backup)
        server.apply(workspace, library)
        server.restart()
        assertArrayEquals(PNG, server.bytes(stays))
        assertTrue(server.store().cover(stays.libraryId)!!.chosen)
        assertNull(server.library().entryById(later.libraryId))
        // The cover of the work that left comes back with the undo.
        server.workspace().requestUndo()
        server.restart()
        assertArrayEquals(PNG + 1, server.bytes(later))
    }

    @Test
    fun `a swap interrupted at any step ends with the covers of the file`() {
        val origin = Server("origin")
        val entry = origin.work("Work", PNG + 5)
        val backup = origin.file(origin.archives.create(covers, BackupOrigin.MANUAL, null))
        for (interrupted in listOf("swap", "covers", "covers-move", "deletions", "report", "marker")) {
            val target = Server("target-$interrupted")
            target.work("Previous", PNG + 6)
            target.apply(target.prepare(backup), covers)
            target.fixture.persistence.close()
            assertThrows<IllegalStateException> {
                RestoreSwap.applyPending(
                    target.restore,
                    target.data.resolve("business.sqlite"),
                    target.data.resolve("downloads/library"),
                    target.coverFolder,
                ) { step ->
                    check(step != interrupted) { "stopped at $step" }
                }
            }
            target.restart()
            assertArrayEquals(PNG + 5, target.bytes(entry), interrupted)
        }
    }

    private companion object {
        const val ADMIN = "00000000-0000-4000-8000-000000000001"
        val PNG: ByteArray =
            Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==",
            )
    }
}
