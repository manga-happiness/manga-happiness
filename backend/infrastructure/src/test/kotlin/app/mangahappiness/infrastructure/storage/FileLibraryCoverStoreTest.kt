package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryCoverPersistenceAdapter
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

@WithPersistence
class FileLibraryCoverStoreTest {
    @TempDir lateinit var directory: Path

    // A recent instant: an old temporary must not get a modification time before 1970, which some
    // filesystems do not keep.
    private var time = 1_796_000_000_000L

    private fun setup(): Triple<PersistenceFixture, LibraryCoverStore, Path> {
        val fixture =
            PersistenceFixture(directory.resolve("business.sqlite")).also { it.installFixtureSource() }
        val root = directory.resolve("library-covers")
        return Triple(fixture, FileLibraryCoverStore(root, fixture.bean<LibraryCoverPersistenceAdapter>(), { time }), root)
    }

    private fun entry(
        fixture: PersistenceFixture,
        id: String,
    ): LibraryEntry {
        val manga = Manga(SourceReference("source", id, """{"id":"$id"}"""), "Title $id", "https://example.test/$id.png")
        return libraryRepository(fixture).add(CatalogSnapshot(MangaDetails(manga, emptyList(), "fixture-a"), 1))
    }

    private fun files(root: Path): List<String> = Files.list(root).use { stream -> stream.map { it.fileName.toString() }.sorted().toList() }

    @Test
    fun `names each cover by its library entry with the extension of its type and streams the stored bytes`() {
        val (fixture, store, root) = setup()
        val entry = entry(fixture, "one")
        val bytes = byteArrayOf(1, 2, 3)
        val saved = store.save(entry.libraryId, entry.bindingRevision, "image/png", bytes, "https://example.test/one.png")!!
        assertEquals(64, saved.sha256.length)
        assertEquals(listOf("${entry.libraryId}.png"), files(root))
        assertEquals(saved, store.cover(entry.libraryId))
        assertArrayEquals(bytes, store.open(saved)!!.use { it.readAllBytes() })
        assertEquals(mapOf(entry.libraryId to saved), store.covers())
    }

    @Test
    fun `a replacement overwrites the entry file and a new type removes the old extension`() {
        val (fixture, store, root) = setup()
        val first = entry(fixture, "one")
        val second = entry(fixture, "two")
        val a = store.save(first.libraryId, first.bindingRevision, "image/png", byteArrayOf(7), null)!!
        store.save(second.libraryId, second.bindingRevision, "image/png", byteArrayOf(7), null)!!
        assertEquals(listOf("${first.libraryId}.png", "${second.libraryId}.png").sorted(), files(root))
        val png = store.save(first.libraryId, first.bindingRevision, "image/png", byteArrayOf(8), null)!!
        assertNotEquals(a.sha256, png.sha256)
        assertArrayEquals(byteArrayOf(8), store.open(png)!!.use { it.readAllBytes() })
        val webp = store.save(first.libraryId, first.bindingRevision, "image/webp", byteArrayOf(9), null)!!
        assertEquals(listOf("${first.libraryId}.webp", "${second.libraryId}.png").sorted(), files(root))
        assertEquals(webp, store.cover(first.libraryId))
        store.remove(second.libraryId)
        assertEquals(listOf("${first.libraryId}.webp"), files(root))
        assertNull(store.cover(second.libraryId))
    }

    @Test
    fun `stale bindings and removed entries keep the previous cover`() {
        val (fixture, store, root) = setup()
        val entry = entry(fixture, "one")
        val kept = store.save(entry.libraryId, entry.bindingRevision, "image/png", byteArrayOf(1), null)!!
        assertNull(store.save(entry.libraryId, entry.bindingRevision + 1, "image/png", byteArrayOf(2), null))
        assertNull(store.save("lib-missing", 1, "image/png", byteArrayOf(1), null))
        assertEquals(listOf("${entry.libraryId}.png"), files(root))
        assertEquals(kept, store.cover(entry.libraryId))
        assertArrayEquals(byteArrayOf(1), store.open(kept)!!.use { it.readAllBytes() })
    }

    @Test
    fun `a missing file means no stored copy`() {
        val (fixture, store, root) = setup()
        val entry = entry(fixture, "one")
        val saved = store.save(entry.libraryId, entry.bindingRevision, "image/png", byteArrayOf(1), null)!!
        Files.delete(root.resolve("${entry.libraryId}.png"))
        assertNull(store.cover(entry.libraryId))
        assertNull(store.open(saved))
        assertTrue(store.covers().isEmpty())
        assertNotNull(store.save(entry.libraryId, entry.bindingRevision, "image/png", byteArrayOf(1), null))
        assertNotNull(store.cover(entry.libraryId))
    }

    @Test
    fun `removing an entry cascades its row and the sweep deletes orphans and old temporaries`() {
        val (fixture, store, root) = setup()
        val kept = entry(fixture, "one")
        val removed = entry(fixture, "two")
        store.save(kept.libraryId, kept.bindingRevision, "image/png", byteArrayOf(1), null)!!
        store.save(removed.libraryId, removed.bindingRevision, "image/png", byteArrayOf(2), null)!!
        libraryRepository(fixture).removeById(removed.libraryId)
        assertNull(store.cover(removed.libraryId))
        Files.write(root.resolve("lib-orphan.jpg"), byteArrayOf(9))
        val oldTemporary = Files.write(root.resolve(".cover-old.tmp"), byteArrayOf(1))
        Files.setLastModifiedTime(oldTemporary, FileTime.fromMillis(time - 3_600_001))
        val freshTemporary = Files.write(root.resolve(".cover-fresh.tmp"), byteArrayOf(1))
        Files.setLastModifiedTime(freshTemporary, FileTime.fromMillis(time))
        Files.write(root.resolve("unrelated.txt"), byteArrayOf(1))
        store.sweep()
        assertEquals(listOf(".cover-fresh.tmp", "${kept.libraryId}.png", "unrelated.txt").sorted(), files(root))
    }

    @Test
    fun `the sweep tolerates a volume without covers`() {
        val (_, store, root) = setup()
        store.sweep()
        assertFalse(Files.exists(root))
    }

    @Test
    fun `usage counts only cover files and removing all frees them while entries and foreign files stay`() {
        val (fixture, store, root) = setup()
        assertEquals(0, store.usageBytes())
        assertEquals(0, store.removeAll())
        val first = entry(fixture, "one")
        val second = entry(fixture, "two")
        store.save(first.libraryId, first.bindingRevision, "image/png", ByteArray(3), null)!!
        store.save(second.libraryId, second.bindingRevision, "image/webp", ByteArray(5), null)!!
        Files.writeString(root.resolve("notes.txt"), "foreign")
        assertEquals(8, store.usageBytes())

        assertEquals(8, store.removeAll())
        assertEquals(0, store.usageBytes())
        assertEquals(listOf("notes.txt"), files(root))
        assertEquals(emptyMap<String, Any>(), store.covers())
        assertNull(store.cover(first.libraryId))
        assertNotNull(libraryRepository(fixture).entryById(first.libraryId))
        assertNotNull(libraryRepository(fixture).entryById(second.libraryId))

        val again = store.save(first.libraryId, first.bindingRevision, "image/png", byteArrayOf(4, 2), null)!!
        assertEquals(again, store.cover(first.libraryId))
        assertEquals(2, store.usageBytes())
    }
}
