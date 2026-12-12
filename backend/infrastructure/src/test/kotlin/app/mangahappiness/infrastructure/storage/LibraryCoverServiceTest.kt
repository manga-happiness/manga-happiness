package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.services.LibraryCoverService
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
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
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.lang.reflect.Proxy
import java.nio.file.Path

@WithPersistence
class LibraryCoverServiceTest {
    @TempDir lateinit var directory: Path
    private val images = ArrayDeque<() -> SourceImage>()
    private var coverCalls = 0
    private val runtime =
        Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, _ ->
            when (method.name) {
                "cover" -> {
                    coverCalls++
                    (images.removeFirstOrNull() ?: throw SourceFailure("RUNTIME_UNAVAILABLE")).invoke()
                }

                else -> {
                    error("Unexpected runtime call ${method.name}")
                }
            }
        } as SourceRuntime

    private lateinit var fixture: PersistenceFixture
    private lateinit var library: LibraryPersistenceAdapter

    private fun service(): LibraryCoverService {
        fixture =
            PersistenceFixture(directory.resolve("business.sqlite")).also { it.installFixtureSource() }
        library = libraryRepository(fixture)
        return LibraryCoverService(runtime, library, fixture.bean())
    }

    private fun entry(coverUrl: String? = "https://example.test/cover.png"): LibraryEntry =
        library.add(
            CatalogSnapshot(
                MangaDetails(Manga(SourceReference("source", "manga", """{"id":"manga"}"""), "Title", coverUrl), emptyList(), "fixture-a"),
                1,
            ),
        )

    private fun image(
        bytes: ByteArray,
        type: String = "image/png",
        length: Long? = bytes.size.toLong(),
    ): () -> SourceImage = { SourceImage(type, length, ByteArrayInputStream(bytes)) }

    private fun body(
        service: LibraryCoverService,
        id: String,
    ): ByteArray = service.serve(id).open().use { it.readAllBytes() }

    @Test
    fun `invalid oversized and truncated covers are rejected and keep the previous copy`() {
        val service = service()
        val saved = entry()
        images += image(byteArrayOf(1, 2, 3))
        val original = service.refresh(saved.libraryId)
        images += image(byteArrayOf(4), type = "text/html")
        images += image(ByteArray(8 * 1024 * 1024 + 1), length = null)
        images += image(byteArrayOf(5, 6), length = 3)
        images += image(ByteArray(0))
        for (code in listOf("INVALID_IMAGE", "COVER_TOO_LARGE", "TRUNCATED_IMAGE", "TRUNCATED_IMAGE", "RUNTIME_UNAVAILABLE")) {
            assertEquals(code, assertThrows(SourceFailure::class.java) { service.refresh(saved.libraryId) }.code)
            assertEquals(original, service.stored(saved.libraryId))
        }
        assertArrayEquals(byteArrayOf(1, 2, 3), body(service, saved.libraryId))
        images += image(byteArrayOf(7), type = "IMAGE/WEBP; charset=binary")
        val replaced = service.refresh(saved.libraryId)
        assertNotEquals(original.sha256, replaced.sha256)
        assertEquals("image/webp", replaced.contentType)
    }

    @Test
    fun `stored covers are served without the runner and missing copies are captured once`() {
        val service = service()
        val saved = entry()
        images += image(byteArrayOf(9, 9))
        val first = service.serve(saved.libraryId)
        assertEquals(1, coverCalls)
        assertEquals(service.stored(saved.libraryId)?.sha256, first.sha256)
        repeat(3) { assertArrayEquals(byteArrayOf(9, 9), body(service, saved.libraryId)) }
        assertEquals(1, coverCalls)
    }

    @Test
    fun `quiet captures never fail and detached entries keep only their stored copy`() {
        val service = service()
        val saved = entry()
        service.captureQuietly(saved.libraryId)
        assertNull(service.stored(saved.libraryId))
        images += image(byteArrayOf(3))
        service.captureQuietly(saved.libraryId)
        fixture.write {
            val detached =
                ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.libraryId eq saved.libraryId }) {
                    it[sourceId] = null
                    it[mangaId] = null
                }
            assertEquals(1, detached)
        }
        assertArrayEquals(byteArrayOf(3), body(service, saved.libraryId))
        assertEquals("LIBRARY_SOURCE_UNKNOWN", assertThrows(SourceFailure::class.java) { service.refresh(saved.libraryId) }.code)
        service.remove(saved.libraryId)
        assertEquals("COVER_NOT_FOUND", assertThrows(SourceFailure::class.java) { service.serve(saved.libraryId) }.code)
        assertEquals(2, coverCalls)
    }

    @Test
    fun `an entry without a cover address has no cover`() {
        val service = service()
        val saved = entry(coverUrl = null)
        assertEquals("COVER_NOT_FOUND", assertThrows(SourceFailure::class.java) { service.serve(saved.libraryId) }.code)
        assertEquals("LIBRARY_NOT_FOUND", assertThrows(SourceFailure::class.java) { service.serve("lib-missing") }.code)
        assertEquals(0, coverCalls)
    }

    @Test
    fun `a cover removed with all others is captured again on the next request`() {
        val service = service()
        val saved = entry()
        images += image(byteArrayOf(1, 2, 3))
        val original = service.refresh(saved.libraryId)
        assertEquals(3, fixture.bean<LibraryCoverStore>().removeAll())
        assertNull(service.stored(saved.libraryId))
        images += image(byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), body(service, saved.libraryId))
        assertEquals(2, coverCalls)
        assertEquals(original.sha256, service.stored(saved.libraryId)?.sha256)
        assertArrayEquals(byteArrayOf(1, 2, 3), body(service, saved.libraryId))
        assertEquals(2, coverCalls)
    }
}
