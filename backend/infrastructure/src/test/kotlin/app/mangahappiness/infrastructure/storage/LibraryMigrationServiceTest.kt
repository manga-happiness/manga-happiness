package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.services.LibraryCoverService
import app.mangahappiness.application.services.LibraryMigrationService
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaPage
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.library.WorkMetadataEdit
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.lang.reflect.Proxy
import java.nio.file.Path

@Timeout(20)
@WithPersistence
class LibraryMigrationServiceTest {
    @TempDir lateinit var directory: Path
    private var destinationCover: String? = null
    private var destinationDescription: String? = null
    private var coverFails = false
    private val runtime =
        Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, args ->
            when (method.name) {
                "sources" -> {
                    listOf("a", "b", "c").map { SourceDescriptor(it, it, "en-us", "1.0.0", emptyMap(), "fixture-a") }
                }

                "search" -> {
                    val source = args!![0] as String
                    val page = args[1] as Int
                    val query = args[2] as String
                    MangaPage(
                        listOf(
                            Manga(
                                SourceReference(source, "18446744073709551615-$page", """{"opaque":"destination-$page"}"""),
                                "Editorial $query",
                            ),
                        ),
                        page,
                        page == 1,
                    )
                }

                "details" -> {
                    val reference = args!![0] as SourceReference
                    MangaDetails(
                        Manga(reference, "Validated destination", destinationCover, destinationDescription),
                        emptyList(),
                        "fixture-a",
                    )
                }

                "cover" -> {
                    if (coverFails) throw SourceFailure("TIMEOUT")
                    val bytes = (args!![0] as SourceReference).sourceId.toByteArray()
                    SourceImage("image/png", bytes.size.toLong(), ByteArrayInputStream(bytes))
                }

                "filters" -> {
                    emptyList<Any>()
                }

                "state" -> {
                    RuntimeState(emptyList(), emptyList())
                }

                else -> {
                    error("Unexpected runtime call ${method.name}")
                }
            }
        } as SourceRuntime

    private fun sources(
        database: PersistenceFixture,
        library: LibraryRepository,
    ): SourceService {
        val queue = BusinessRepositories(database)
        return SourceService(
            runtime,
            queue,
            MemoryTransientCatalog(),
            queue,
            library = library,
            cacheSettings = queue,
            installations = SourceRepositories(database),
        )
    }

    private fun original(
        library: LibraryRepository,
        cover: String? = null,
    ): LibraryEntry =
        library.add(
            CatalogSnapshot(
                MangaDetails(Manga(SourceReference("a", "origin", "{}"), "Original editorial title", cover), emptyList(), "fixture-a"),
                10,
            ),
        )

    private fun failure(block: () -> Unit): String = assertThrows(SourceFailure::class.java) { block() }.code

    @Test
    fun `a catalog search result is confirmed explicitly while conflicts stale bindings and missing results preserve the entry`() {
        val database = PersistenceFixture(directory.resolve("migration.sqlite"))
        for (source in listOf("a", "b", "c")) database.installFixtureSource(source)
        val storage = SourceRepositories(database)
        val library = libraryRepository(database, { 42 })
        val original = original(library)
        val sources = sources(database, library)
        val service = LibraryMigrationService(library, storage, sources)
        assertEquals(listOf("b", "c"), service.targets(original.libraryId).map { it.sourceId })
        // Only works the catalog search returned can be chosen.
        assertEquals(
            "MIGRATION_SELECTION_EXPIRED",
            failure { service.confirm(original.libraryId, original.bindingRevision, "b", "18446744073709551615-1") },
        )
        val page1 = sources.search("b", 1, "Edited title", emptyMap(), requestId = "first")
        val page2 = sources.search("b", 2, "Edited title", emptyMap(), requestId = "second")
        assertTrue(page1.hasNextPage)
        assertEquals(original, library.entryById(original.libraryId))
        assertEquals(
            "MIGRATION_TARGET_UNAVAILABLE",
            failure { service.confirm(original.libraryId, original.bindingRevision, "a", "origin") },
        )
        val destination = page1.items.single()
        val conflict = library.add(CatalogSnapshot(MangaDetails(destination, emptyList(), "fixture-a"), 1))
        assertEquals(
            "LIBRARY_BINDING_CONFLICT",
            failure { service.confirm(original.libraryId, original.bindingRevision, "b", destination.reference.id) },
        )
        library.removeById(conflict.libraryId)
        val migrated = service.confirm(original.libraryId, original.bindingRevision, "b", destination.reference.id)
        assertEquals(original.libraryId, migrated.libraryId)
        assertEquals(original.addedAt, migrated.addedAt)
        assertEquals("Validated destination", migrated.snapshot.details.manga.title)
        assertEquals("b", migrated.canonicalSourceId)
        assertEquals(
            "STALE_LIBRARY_BINDING",
            failure {
                service.confirm(
                    original.libraryId,
                    original.bindingRevision,
                    "c",
                    page2.items
                        .single()
                        .reference.id,
                )
            },
        )
        val removed = sources.search("c", 1, "Current", emptyMap(), requestId = "removed-target").items.single()
        storage.removeInstallation("c", "fixture-a")
        assertEquals(
            "MIGRATION_TARGET_UNAVAILABLE",
            failure { service.confirm(migrated.libraryId, migrated.bindingRevision, "c", removed.reference.id) },
        )
        assertEquals(migrated, library.entryById(migrated.libraryId))
    }

    @Test
    fun `without keeping downloads only the chapters downloaded before the migration are deleted after it commits`() {
        val database = PersistenceFixture(directory.resolve("downloads.sqlite"))
        for (source in listOf("a", "b", "c")) database.installFixtureSource(source)
        val storage = SourceRepositories(database)
        val library = libraryRepository(database)
        val downloads = database.bean<DownloadedChapterStore>()
        val original = original(library)
        val chapter =
            downloads
                .register(
                    DownloadedChapter(
                        id = "kept-or-deleted",
                        libraryId = original.libraryId,
                        chapterKey = null,
                        sourceId = "a",
                        mangaId = "origin",
                        chapterId = "c1",
                        chapterNumber = "1",
                        mangaTitle = "Original editorial title",
                        chapterName = "Chapter 1",
                        relativePath = "library/original/chapter-1",
                        format = OutputFormat.FOLDER,
                        fileCount = 1,
                        bytes = 0,
                        origin = DownloadOrigin.DOWNLOADED,
                        createdAt = 1,
                    ),
                ).chapter
        val sources = sources(database, library)
        val deleted = mutableListOf<String>()
        val service =
            LibraryMigrationService(
                library,
                storage,
                sources,
                downloads = downloads,
                deleteDownloaded = { current ->
                    deleted += current.id
                    downloads.delete(current.id, current.relativePath)
                },
            )
        val kept = sources.search("b", 1, "Title", emptyMap(), requestId = "kept").items.first()
        val first = service.confirm(original.libraryId, original.bindingRevision, "b", kept.reference.id, keepDownloads = true)
        assertTrue(deleted.isEmpty())
        assertEquals(chapter, downloads.downloaded(chapter.id))
        val next = sources.search("c", 1, "Title", emptyMap(), requestId = "deleted").items.first()
        service.confirm(first.libraryId, first.bindingRevision, "c", next.reference.id, keepDownloads = false)
        assertEquals(listOf(chapter.id), deleted)
        assertEquals(null, downloads.downloaded(chapter.id))
    }

    @Test
    fun `without the source title the work keeps its title through the migration and later refreshes`() {
        val database = PersistenceFixture(directory.resolve("title.sqlite"))
        for (source in listOf("a", "b", "c")) database.installFixtureSource(source)
        val storage = SourceRepositories(database)
        val library = libraryRepository(database)
        val original = original(library)
        val sources = sources(database, library)
        val service = LibraryMigrationService(library, storage, sources)
        val kept = sources.search("b", 1, "Title", emptyMap(), requestId = "kept-title").items.first()
        val migrated = service.confirm(original.libraryId, original.bindingRevision, "b", kept.reference.id, useSourceTitle = false)
        assertEquals("Original editorial title", migrated.snapshot.details.manga.title)
        assertEquals("b", migrated.canonicalSourceId)
        val refreshed =
            CatalogSnapshot(
                MangaDetails(Manga(migrated.snapshot.details.manga.reference, "Refreshed source title"), emptyList(), "fixture-a"),
                20,
            )
        assertTrue(library.updateSnapshot(migrated.binding!!, migrated.membershipRevision, refreshed))
        assertEquals(
            "Original editorial title",
            library
                .entryById(original.libraryId)!!
                .snapshot.details.manga.title,
        )
        val next = sources.search("c", 1, "Title", emptyMap(), requestId = "source-title").items.first()
        val renamed = service.confirm(migrated.libraryId, library.entryById(original.libraryId)!!.bindingRevision, "c", next.reference.id)
        assertEquals("Validated destination", renamed.snapshot.details.manga.title)
        // The name the work showed keeps finding it; the previous source's own name goes with it.
        assertEquals(listOf("Original editorial title"), renamed.metadata.alternativeTitles)
        assertFalse(renamed.metadata.titleChosen)
    }

    @Test
    fun `each choice of a migration keeps or replaces only its own value`() {
        for (title in listOf(true, false)) {
            for (description in listOf(true, false)) {
                for (cover in listOf(true, false)) {
                    val database = PersistenceFixture(directory.resolve("choices-$title-$description-$cover.sqlite"))
                    for (source in listOf("a", "b")) database.installFixtureSource(source)
                    val storage = SourceRepositories(database)
                    val library = libraryRepository(database)
                    val covers = LibraryCoverService(runtime, library, database.bean<LibraryCoverStore>())
                    destinationCover = "https://example.test/new-cover.png"
                    destinationDescription = "New description"
                    val added = original(library)
                    val edited =
                        library.editMetadata(added.libraryId, 1, WorkMetadataEdit("My name", "My description", listOf("My other name")))
                    covers.upload(edited.libraryId, "image/png", byteArrayOf(1, 2, 3))
                    val sources = sources(database, library)
                    val service = LibraryMigrationService(library, storage, sources, covers)
                    val target = sources.search("b", 1, "Title", emptyMap()).items.first()
                    val migrated =
                        service.confirm(
                            edited.libraryId,
                            edited.bindingRevision,
                            "b",
                            target.reference.id,
                            useSourceTitle = title,
                            useSourceCover = cover,
                            useSourceDescription = description,
                        )
                    val manga = migrated.snapshot.details.manga
                    assertEquals(if (title) "Validated destination" else "My name", manga.title)
                    assertEquals(if (description) "New description" else "My description", manga.description)
                    assertEquals(!title, migrated.metadata.titleChosen)
                    assertEquals(!description, migrated.metadata.descriptionChosen)
                    assertEquals("Validated destination", migrated.metadata.sourceTitle)
                    assertEquals(!cover, covers.stored(edited.libraryId)!!.chosen)
                    val bytes = covers.serve(edited.libraryId).open().use { it.readAllBytes() }
                    assertEquals(if (cover) "b" else "\u0001\u0002\u0003", String(bytes))
                    // What a person added stays; the previous name joins it only when it changed.
                    assertEquals(
                        listOf(
                            if (title) null else "Validated destination",
                            "My other name",
                            "Original editorial title",
                            if (title) "My name" else null,
                        ).filterNotNull()
                            .toSet(),
                        migrated.metadata.alternativeTitles.toSet(),
                    )

                    // A refresh of the new source changes only what follows it.
                    val refreshed =
                        CatalogSnapshot(
                            MangaDetails(
                                Manga(manga.reference, "Later title", "https://example.test/later.png", "Later description"),
                                emptyList(),
                                "fixture-a",
                            ),
                            30,
                        )
                    assertTrue(library.updateSnapshot(migrated.binding!!, migrated.membershipRevision, refreshed))
                    covers.captureIfChanged(edited.libraryId)
                    val later = library.entryById(edited.libraryId)!!
                    assertEquals(if (title) "Later title" else "My name", later.snapshot.details.manga.title)
                    assertEquals(if (description) "Later description" else "My description", later.snapshot.details.manga.description)
                    if (cover) assertEquals("https://example.test/later.png", covers.stored(edited.libraryId)!!.sourceCoverUrl)
                    assertEquals(!cover, covers.stored(edited.libraryId)!!.chosen)
                }
            }
        }
    }

    @Test
    fun `a work without a stored cover always takes the cover of the new source`() {
        val database = PersistenceFixture(directory.resolve("no-cover.sqlite"))
        for (source in listOf("a", "b")) database.installFixtureSource(source)
        val library = libraryRepository(database)
        val covers = LibraryCoverService(runtime, library, database.bean<LibraryCoverStore>())
        destinationCover = "https://example.test/new-cover.png"
        val original = original(library)
        val sources = sources(database, library)
        val service = LibraryMigrationService(library, SourceRepositories(database), sources, covers)
        val target = sources.search("b", 1, "Title", emptyMap()).items.first()
        service.confirm(original.libraryId, original.bindingRevision, "b", target.reference.id, useSourceCover = false)
        assertEquals(false, covers.stored(original.libraryId)?.chosen)
    }

    @Test
    fun `a confirmed migration replaces the stored cover only when the destination cover is obtained`() {
        val database = PersistenceFixture(directory.resolve("covers.sqlite"))
        for (source in listOf("a", "b", "c")) database.installFixtureSource(source)
        val storage = SourceRepositories(database)
        val library = libraryRepository(database)
        val covers = LibraryCoverService(runtime, library, database.bean<LibraryCoverStore>())
        val original = original(library, "https://a.test/c.png")
        val first = covers.refresh(original.libraryId)
        val sources = sources(database, library)
        val service = LibraryMigrationService(library, storage, sources, covers = covers)
        destinationCover = "https://b.test/c.png"
        coverFails = true
        val failed = sources.search("b", 1, "Title", emptyMap(), requestId = "failed-cover").items.single()
        val kept = service.confirm(original.libraryId, original.bindingRevision, "b", failed.reference.id)
        assertEquals("b", kept.canonicalSourceId)
        assertEquals(first, covers.stored(original.libraryId))
        coverFails = false
        val next = sources.search("c", 1, "Title", emptyMap(), requestId = "new-cover").items.single()
        service.confirm(kept.libraryId, kept.bindingRevision, "c", next.reference.id)
        val replaced = covers.stored(original.libraryId)!!
        assertNotEquals(first.sha256, replaced.sha256)
        assertEquals("c", covers.serve(original.libraryId).open().use { String(it.readAllBytes()) })
    }
}
