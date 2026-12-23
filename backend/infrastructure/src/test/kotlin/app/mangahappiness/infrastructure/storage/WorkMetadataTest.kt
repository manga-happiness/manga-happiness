package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.services.LibraryCoverService
import app.mangahappiness.application.services.WorkMetadataService
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.library.LibraryRuleViolation
import app.mangahappiness.domain.models.library.WorkMetadataEdit
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryCoverPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.Proxy
import java.nio.file.Path

@WithPersistence
class WorkMetadataTest {
    @TempDir lateinit var directory: Path
    private var sourceCover = byteArrayOf(9)
    private var coverCalls = 0
    private val runtime =
        Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, _ ->
            check(method.name == "cover") { "Unexpected runtime call ${method.name}" }
            coverCalls++
            SourceImage("image/png", sourceCover.size.toLong(), ByteArrayInputStream(sourceCover))
        } as SourceRuntime
    private lateinit var fixture: PersistenceFixture
    private lateinit var library: LibraryPersistenceAdapter
    private lateinit var covers: LibraryCoverService
    private lateinit var metadata: WorkMetadataService

    private fun open() {
        fixture = PersistenceFixture(directory.resolve("business.sqlite")).also { it.installFixtureSource() }
        library = libraryRepository(fixture)
        covers = LibraryCoverService(runtime, library, fixture.bean())
        metadata = WorkMetadataService(library, covers, HeaderImageInspector())
    }

    private fun snapshot(
        title: String,
        description: String? = "From the source",
        titles: List<String> = emptyList(),
        cover: String = "https://example.test/cover.png",
        at: Long = 1,
        chapters: List<Chapter> = emptyList(),
    ) = CatalogSnapshot(
        MangaDetails(
            Manga(SourceReference("source", "manga", """{"id":"manga"}"""), title, cover, description, alternateTitles = titles),
            chapters,
            "fixture-a",
        ),
        at,
    )

    private fun refresh(
        entry: LibraryEntry,
        snapshot: CatalogSnapshot,
    ): LibraryEntry {
        assertTrue(library.updateSnapshot(entry.binding!!, entry.membershipRevision, snapshot))
        return library.entryById(entry.libraryId)!!
    }

    private fun shown(entry: LibraryEntry) = entry.snapshot.details.manga

    @Test
    fun `what a person chose wins over every refresh until they return to the source`() {
        open()
        val added = library.add(snapshot("Ore dake", titles = listOf("Na Honjaman")))
        assertEquals(listOf("Na Honjaman"), added.metadata.alternativeTitles)
        val edited = metadata.edit(added.libraryId, added.metadata.revision, WorkMetadataEdit(" Solo Leveling ", "", listOf("Na Honjaman")))
        assertEquals("Solo Leveling", shown(edited).title)
        assertNull(shown(edited).description)
        assertEquals("Ore dake", edited.metadata.sourceTitle)
        assertEquals("From the source", edited.metadata.sourceDescription)
        assertEquals(setOf("Na Honjaman", "Ore dake"), edited.metadata.alternativeTitles.toSet())

        val refreshed = refresh(edited, snapshot("Ore dake 2", "Changed", listOf("Other"), at = 2))
        assertEquals("Solo Leveling", shown(refreshed).title)
        assertNull(shown(refreshed).description)
        assertEquals("Ore dake 2", refreshed.metadata.sourceTitle)
        assertEquals(setOf("Ore dake 2", "Other", "Ore dake"), refreshed.metadata.alternativeTitles.toSet())
        // A source refresh starts from the source's values, never from the chosen ones.
        assertEquals("Ore dake 2", refreshed.sourceSnapshot.details.manga.title)
        assertEquals("Changed", refreshed.sourceSnapshot.details.manga.description)

        val back = metadata.edit(added.libraryId, refreshed.metadata.revision, WorkMetadataEdit(null, null, emptyList()))
        assertEquals("Ore dake 2", shown(back).title)
        assertEquals("Changed", shown(back).description)
        assertEquals(listOf("Solo Leveling"), back.metadata.alternativeTitles)
        val followed = refresh(back, snapshot("Ore dake 3", "Again", listOf("Other"), at = 3))
        assertEquals("Ore dake 3", shown(followed).title)
        assertEquals("Again", shown(followed).description)
        // "Other" was removed by a person, so the source does not bring it back.
        assertEquals(listOf("Solo Leveling"), followed.metadata.alternativeTitles)
    }

    @Test
    fun `works from before keep their names and learn the source's with the next refresh`() {
        val upgraded =
            PersistenceFixture(directory.resolve("upgraded.sqlite"), listOf(BusinessPersistence.MIGRATIONS, "classpath:db/work-metadata"))
        upgraded.installFixtureSource()
        val works = upgraded.bean<LibraryRepository>()
        val kept = works.entryById("lib-kept")!!
        assertEquals("Kept name", shown(kept).title)
        assertTrue(kept.metadata.titleChosen)
        assertFalse(kept.metadata.descriptionChosen)
        assertEquals(1, kept.metadata.revision)
        assertEquals(emptyList<String>(), kept.metadata.alternativeTitles)
        assertFalse(works.entryById("lib-plain")!!.metadata.titleChosen)
        // No current cover is taken for one a person chose.
        assertFalse(upgraded.bean<LibraryCoverPersistenceAdapter>().find("lib-kept")!!.chosen)
        val refreshed =
            CatalogSnapshot(
                MangaDetails(
                    Manga(SourceReference("source", "m-kept", "{}"), "Source name", alternateTitles = listOf("Other name")),
                    emptyList(),
                    "fixture-a",
                ),
                2,
            )
        assertTrue(works.updateSnapshot(kept.binding!!, kept.membershipRevision, refreshed))
        val current = works.entryById("lib-kept")!!
        assertEquals("Kept name", shown(current).title)
        assertEquals("Source name", current.metadata.sourceTitle)
        assertEquals(listOf("Source name", "Other name"), current.metadata.alternativeTitles)
    }

    @Test
    fun `an edit over a stale revision changes nothing`() {
        open()
        val added = library.add(snapshot("Work"))
        val first = metadata.edit(added.libraryId, 1, WorkMetadataEdit("Ana", null, emptyList()))
        val conflict =
            assertThrows(SourceFailure::class.java) { metadata.edit(added.libraryId, 1, WorkMetadataEdit("Bia", "Other", listOf("X"))) }
        assertEquals("STALE_WORK_METADATA", conflict.code)
        assertEquals(first, library.entryById(added.libraryId))
        assertThrows(LibraryRuleViolation::class.java) { metadata.edit(added.libraryId, 2, WorkMetadataEdit(" ", null, emptyList())) }
        assertEquals(first, library.entryById(added.libraryId))
        assertEquals(
            "LIBRARY_NOT_FOUND",
            assertThrows(SourceFailure::class.java) { metadata.edit("mh-missing", 1, WorkMetadataEdit("X", null, emptyList())) }.code,
        )
    }

    @Test
    fun `chapter numbers are recognized by the source's title whatever the work is called`() {
        open()
        val chapters =
            listOf("Level 99 - Capítulo 12", "Level 99 - Especial").mapIndexed { index, name ->
                Chapter(SourceReference("source", "c$index", "{}"), "manga", name, null)
            }
        val added = library.add(snapshot("Level 99", chapters = chapters))
        val edited = metadata.edit(added.libraryId, 1, WorkMetadataEdit("Nível máximo", null, emptyList()))
        val refreshed = refresh(edited, snapshot("Level 99", chapters = chapters, at = 2))
        assertEquals(
            listOf("12", null),
            refreshed.snapshot.details.chapters
                .map { it.canonicalNumber?.text },
        )
        assertEquals(added.chapters.map { it.key }, refreshed.chapters.map { it.key })
        val special =
            refreshed.snapshot.details.chapters
                .last()
        assertNull(ChapterNumber.recognize(special.number, special.name, shown(refreshed).recognizedTitle))
    }

    @Test
    fun `a work without a source is edited and searched by every name`() {
        open()
        val added = library.add(snapshot("Work", titles = listOf("Pokémon")))
        fixture.write {
            ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.libraryId eq added.libraryId }) {
                it[sourceId] = null
                it[mangaId] = null
            }
        }
        val edited = metadata.edit(added.libraryId, 1, WorkMetadataEdit("Renamed", "Mine", listOf("Extra")))
        assertEquals("Mine", shown(edited).description)
        val candidate = library.candidates().single()
        assertEquals("Renamed", candidate.title)
        // Folded and without the removed name.
        assertEquals(setOf("work", "extra"), candidate.alternativeTitles.toSet())
        covers.upload(added.libraryId, "image/png", byteArrayOf(1))
        assertTrue(covers.stored(added.libraryId)!!.chosen)
    }

    @Test
    fun `an uploaded cover is recognized by its content and stays until a person changes it`() {
        open()
        val added = library.add(snapshot("Work"))
        covers.captureQuietly(added.libraryId)
        val png =
            java.util.Base64
                .getDecoder()
                .decode(PIXEL)
        listOf(
            "<html>not an image</html>".encodeToByteArray(),
            "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".encodeToByteArray(),
            ByteArray(0),
        ).forEach {
            val refused = assertThrows(LibraryRuleViolation::class.java) { metadata.uploadCover(added.libraryId, it.inputStream()) }
            assertEquals(WorkMetadataService.INVALID_COVER_FILE, refused.code)
        }
        var read = 0L
        val endless =
            object : InputStream() {
                override fun read(): Int = 0.also { read++ }

                override fun read(
                    target: ByteArray,
                    offset: Int,
                    length: Int,
                ): Int = length.also { read += it }
            }
        assertEquals(
            WorkMetadataService.COVER_FILE_TOO_LARGE,
            assertThrows(LibraryRuleViolation::class.java) { metadata.uploadCover(added.libraryId, endless) }.code,
        )
        assertTrue(read <= 9L * 1024 * 1024, "Read $read bytes")
        val interrupted =
            object : InputStream() {
                override fun read(): Int = throw IOException("gone")
            }
        assertThrows(IOException::class.java) { metadata.uploadCover(added.libraryId, interrupted) }
        assertFalse(covers.stored(added.libraryId)!!.chosen)

        val uploaded = metadata.uploadCover(added.libraryId, png.inputStream())
        assertEquals("image/png", uploaded.contentType)
        refresh(added, snapshot("Work", cover = "https://example.test/other.png", at = 2))
        covers.captureIfChanged(added.libraryId)
        covers.captureQuietly(added.libraryId)
        assertArrayEquals(png, covers.serve(added.libraryId).open().use { it.readAllBytes() })

        // "Atualizar capa" returns to the source's, which is followed again.
        sourceCover = byteArrayOf(7)
        assertFalse(covers.refresh(added.libraryId).chosen)
        refresh(added, snapshot("Work", cover = "https://example.test/third.png", at = 3))
        sourceCover = byteArrayOf(8)
        covers.captureIfChanged(added.libraryId)
        assertArrayEquals(byteArrayOf(8), covers.serve(added.libraryId).open().use { it.readAllBytes() })

        // Deleting every cover deletes an uploaded one too, and the source's comes back.
        metadata.uploadCover(added.libraryId, png.inputStream())
        assertEquals(png.size.toLong(), fixture.bean<LibraryCoverStore>().removeAll())
        assertNull(covers.stored(added.libraryId))
        assertArrayEquals(byteArrayOf(8), covers.serve(added.libraryId).open().use { it.readAllBytes() })
        assertFalse(covers.stored(added.libraryId)!!.chosen)
    }

    @Test
    fun `the names of a work are read from snapshots with and without them`() {
        val stored = snapshot("Work", titles = listOf("A", "B")).details
        assertEquals(listOf("A", "B"), CatalogJson.details(CatalogJson.encodeDetails(stored)).manga.alternateTitles)
        val old = CatalogJson.encodeDetails(stored).replace(""","alternateTitles":["A","B"]""", "")
        assertFalse(old.contains("alternateTitles"))
        assertEquals(emptyList<String>(), CatalogJson.details(old).manga.alternateTitles)
    }

    private companion object {
        const val PIXEL = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
    }
}
