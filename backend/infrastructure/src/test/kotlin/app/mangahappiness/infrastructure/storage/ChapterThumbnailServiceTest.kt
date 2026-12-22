package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.services.ChapterThumbnailService
import app.mangahappiness.application.stores.ChapterThumbnailStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path

/** The `chapter-thumbnails` spec: capture only when shown, stored copies served without the runner, lifecycle. */
@WithPersistence
class ChapterThumbnailServiceTest {
    @TempDir lateinit var directory: Path
    private val images = ArrayDeque<() -> SourceImage>()
    private val asked = mutableListOf<String>()
    private var time = 1_000_000L
    private val runtime =
        Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, args ->
            when (method.name) {
                "chapterThumbnail" -> {
                    asked += (args[0] as Chapter).reference.id
                    (images.removeFirstOrNull() ?: throw SourceFailure("RUNTIME_UNAVAILABLE")).invoke()
                }

                else -> {
                    error("Unexpected runtime call ${method.name}")
                }
            }
        } as SourceRuntime

    private lateinit var fixture: PersistenceFixture
    private lateinit var library: LibraryPersistenceAdapter
    private lateinit var store: ChapterThumbnailStore
    private var catalog: CatalogSnapshot? = null

    private fun service(): ChapterThumbnailService {
        fixture = PersistenceFixture(directory.resolve("business.sqlite")).also { it.installFixtureSource() }
        library = libraryRepository(fixture)
        store = fixture.bean()
        return ChapterThumbnailService(runtime, library, store, { _, _ -> catalog }, { time })
    }

    private fun chapter(
        id: String,
        thumbnailUrl: String? = "https://cdn.example.test/$id.jpg",
        mangaId: String = "manga",
    ) = Chapter(SourceReference("source", id, """{"id":"$id"}"""), mangaId, id, id, thumbnailUrl = thumbnailUrl)

    private fun details(
        vararg chapters: Chapter,
        mangaId: String = "manga",
    ) = MangaDetails(Manga(SourceReference("source", mangaId, """{"id":"$mangaId"}"""), "Title"), chapters.toList(), "fixture-a")

    private fun entry(vararg chapters: Chapter): LibraryEntry = library.add(CatalogSnapshot(details(*chapters), 1))

    private fun image(
        bytes: ByteArray,
        type: String = "image/jpeg",
    ): () -> SourceImage = { SourceImage(type, bytes.size.toLong(), ByteArrayInputStream(bytes)) }

    private fun body(
        service: ChapterThumbnailService,
        libraryId: String,
        chapterId: String,
    ): ByteArray = service.library(libraryId, chapterId).open().use { it.readAllBytes() }

    private fun files(): List<String> {
        val root = directory.resolve("chapter-thumbnails")
        return if (Files.isDirectory(root)) {
            Files.list(root).use { stream ->
                stream.map { it.fileName.toString() }.sorted().toList()
            }
        } else {
            emptyList()
        }
    }

    @Test
    fun `the first display captures and stores the thumbnail, which is then served without the runner`() {
        val service = service()
        val saved = entry(chapter("c1"), chapter("c2"))
        images += image(byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), body(service, saved.libraryId, "c1"))
        val stored = store.thumbnail(saved.libraryId, "c1")!!
        assertEquals("https://cdn.example.test/c1.jpg", stored.sourceThumbnailUrl)
        repeat(3) { assertArrayEquals(byteArrayOf(1, 2, 3), body(service, saved.libraryId, "c1")) }
        assertEquals(listOf("c1"), asked)
        // Two chapters with the same image share one file.
        images += image(byteArrayOf(1, 2, 3))
        body(service, saved.libraryId, "c2")
        assertEquals(listOf("${stored.sha256}.jpg"), files())
        assertEquals(3L, store.usageBytes())
        val links = service.libraryLinks(library.entryById(saved.libraryId)!!)
        assertEquals("api/library/entries/${saved.libraryId}/chapters/c1/thumbnail?v=${stored.sha256}", links["c1"])
    }

    @Test
    fun `invalid images keep the previous copy and a repeated failure does not ask the runner again`() {
        val service = service()
        val saved = entry(chapter("c1"))
        images += image(byteArrayOf(4), type = "text/html")
        assertEquals("THUMBNAIL_NOT_FOUND", assertThrows(SourceFailure::class.java) { service.library(saved.libraryId, "c1") }.code)
        assertNull(store.thumbnail(saved.libraryId, "c1"))
        assertEquals("THUMBNAIL_NOT_FOUND", assertThrows(SourceFailure::class.java) { service.library(saved.libraryId, "c1") }.code)
        assertEquals(1, asked.size, "a failure is remembered")
        time += ChapterThumbnailService.FAILURE_TTL_MILLIS + 1
        images += image(ByteArray(8 * 1024 * 1024 + 1))
        assertThrows(SourceFailure::class.java) { service.library(saved.libraryId, "c1") }
        assertEquals(2, asked.size, "the memory ends after its time")
        // Without a runner (it fails to start) nothing is stored either.
        time += ChapterThumbnailService.FAILURE_TTL_MILLIS + 1
        assertThrows(SourceFailure::class.java) { service.library(saved.libraryId, "c1") }
        assertTrue(files().isEmpty())
    }

    @Test
    fun `a new thumbnail address replaces the copy after a valid capture and gets a new link`() {
        val service = service()
        val saved = entry(chapter("c1"))
        images += image(byteArrayOf(1))
        body(service, saved.libraryId, "c1")
        val first = store.thumbnail(saved.libraryId, "c1")!!
        val moved = chapter("c1", "https://cdn.example.test/c1-new.jpg")
        assertTrue(library.updateSnapshot(saved.binding!!, saved.membershipRevision, CatalogSnapshot(details(moved), 2)))
        val unversioned = service.libraryLinks(library.entryById(saved.libraryId)!!)["c1"]
        assertEquals("api/library/entries/${saved.libraryId}/chapters/c1/thumbnail", unversioned)
        // The copy of the old address is no longer current; the next display captures the new one.
        images += image(byteArrayOf(2))
        assertArrayEquals(byteArrayOf(2), body(service, saved.libraryId, "c1"))
        val second = store.thumbnail(saved.libraryId, "c1")!!
        assertNotEquals(first.sha256, second.sha256)
        store.sweep()
        assertEquals(listOf("${second.sha256}.jpg"), files())
    }

    @Test
    fun `detached works and local chapters are served only from stored copies`() {
        val service = service()
        val saved = entry(chapter("c1"), chapter("c2"))
        images += image(byteArrayOf(5))
        body(service, saved.libraryId, "c1")
        fixture.write {
            ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.libraryId eq saved.libraryId }) {
                it[sourceId] = null
                it[mangaId] = null
            }
        }
        assertArrayEquals(byteArrayOf(5), body(service, saved.libraryId, "c1"))
        assertEquals("THUMBNAIL_NOT_FOUND", assertThrows(SourceFailure::class.java) { service.library(saved.libraryId, "c2") }.code)
        val links = service.libraryLinks(library.entryById(saved.libraryId)!!)
        assertTrue("c1" in links && "c2" !in links)
        assertEquals(listOf("c1"), asked)
    }

    @Test
    fun `a baseline deletes the thumbnails of chapters that left the list and a removed work loses them all`() {
        val service = service()
        val saved = entry(chapter("c1"), chapter("c2"))
        images += image(byteArrayOf(1))
        images += image(byteArrayOf(2))
        body(service, saved.libraryId, "c1")
        body(service, saved.libraryId, "c2")
        val migrated =
            library.migrate(
                saved.libraryId,
                saved.bindingRevision,
                CatalogSnapshot(details(chapter("c2", mangaId = "other"), mangaId = "other"), 3),
                "fixture-a",
                null,
            )
        assertNull(store.thumbnail(saved.libraryId, "c1"))
        assertFalse(store.recorded(saved.libraryId).containsKey("c1"))
        assertEquals(setOf("c2"), store.recorded(migrated.libraryId).keys)
        store.sweep()
        assertEquals(1, files().size)
        library.removeById(saved.libraryId)
        assertTrue(store.recorded(saved.libraryId).isEmpty())
        store.sweep()
        assertTrue(files().isEmpty())
    }

    @Test
    fun `deleting every thumbnail frees their files and the next display stores them again`() {
        val service = service()
        val saved = entry(chapter("c1"))
        images += image(byteArrayOf(1, 2))
        body(service, saved.libraryId, "c1")
        assertEquals(2L, store.removeAll())
        assertTrue(files().isEmpty())
        images += image(byteArrayOf(1, 2))
        body(service, saved.libraryId, "c1")
        assertEquals(1, files().size)
    }

    @Test
    fun `the sweep ignores links and keeps temporaries until they are old`() {
        service()
        val root = Files.createDirectories(directory.resolve("chapter-thumbnails"))
        val outside = Files.writeString(directory.resolve("outside.jpg"), "x")
        val link = root.resolve("a".repeat(64) + ".jpg")
        val linked = runCatching { Files.createSymbolicLink(link, outside) }.isSuccess
        Files.writeString(root.resolve(".thumbnail-1.tmp"), "t")
        store.sweep()
        assertTrue(Files.exists(outside))
        if (linked) assertTrue(Files.isSymbolicLink(link), "a link is neither followed nor deleted")
        assertTrue(Files.exists(root.resolve(".thumbnail-1.tmp")))
    }

    @Test
    fun `catalog thumbnails come from the source each time and are never stored`() {
        val service = service()
        catalog = CatalogSnapshot(details(chapter("c9"), chapter("c10", thumbnailUrl = null)), 1)
        images += image(byteArrayOf(7))
        images += image(byteArrayOf(7))
        repeat(2) { assertArrayEquals(byteArrayOf(7), service.catalog("source", "manga", "c9").open().use { it.readAllBytes() }) }
        assertEquals("THUMBNAIL_NOT_FOUND", assertThrows(SourceFailure::class.java) { service.catalog("source", "manga", "c10") }.code)
        assertTrue(files().isEmpty())
        assertEquals(
            "api/catalog/source/manga/chapters/c9/thumbnail",
            service.catalogLink("source", "manga", "c9", "https://x.test/c9.jpg"),
        )
    }
}
