package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.services.LibraryCoverService
import app.mangahappiness.application.services.LibraryMigrationService
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaPage
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.update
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Timeout(20)
@WithPersistence
class LibraryMigrationServiceTest {
    @TempDir lateinit var directory: Path
    private var clock = 100L
    private val entered = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private var destinationCover: String? = null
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
                    if (query == "failure") throw SourceFailure("HTTP_ERROR", true)
                    if (query == "intervention") throw SourceFailure("INTERVENTION_REQUIRED")
                    if (query == "blocked") {
                        entered.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                    }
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
                    MangaDetails(Manga(reference, "Validated destination", destinationCover), emptyList(), "fixture-a")
                }

                "cover" -> {
                    if (coverFails) throw SourceFailure("TIMEOUT")
                    val bytes = (args!![0] as SourceReference).sourceId.toByteArray()
                    SourceImage("image/png", bytes.size.toLong(), ByteArrayInputStream(bytes))
                }

                "cancel" -> {
                    release.countDown()
                    Unit
                }

                else -> {
                    error("Unexpected runtime call ${method.name}")
                }
            }
        } as SourceRuntime

    @Test
    fun `known candidates require explicit current confirmation while pagination partial failure and expiry preserve the entry`() {
        val database = PersistenceFixture(directory.resolve("migration.sqlite"))
        for (source in listOf("a", "b", "c")) database.installFixtureSource(source)
        val queue = BusinessRepositories(database)
        val storage = SourceRepositories(database)
        val library = libraryRepository(database, { 42 })
        val original =
            library.add(
                CatalogSnapshot(
                    MangaDetails(Manga(SourceReference("a", "origin", "{}"), "Original editorial title"), emptyList(), "fixture-a"),
                    10,
                ),
            )
        val sourceService =
            SourceService(
                runtime,
                queue,
                MemoryTransientCatalog(),
                queue,
                library = library,
                cacheSettings = queue,
                installations = storage,
            )
        val service = LibraryMigrationService(library, storage, sourceService, { clock }, ttlMillis = 1000)
        assertEquals(listOf("b", "c"), service.targets(original.libraryId).map { it.sourceId })
        for (blank in listOf("", "   ")) {
            assertEquals(
                "QUERY_REQUIRED",
                assertThrows(SourceFailure::class.java) {
                    service.search(original.libraryId, original.bindingRevision, "b", blank, 1, "blank")
                }.code,
            )
        }
        val page1 = service.search(original.libraryId, original.bindingRevision, "b", "Edited title", 1, "first")
        val page2 = service.search(original.libraryId, original.bindingRevision, "b", "Edited title", 2, "second")
        assertTrue(page1.hasNextPage)
        assertFalse(page2.hasNextPage)
        assertNotEquals(page1.choices.single().id, page2.choices.single().id)
        assertEquals(original, library.entryById(original.libraryId))
        assertEquals(
            "HTTP_ERROR",
            assertThrows(SourceFailure::class.java) {
                service.search(original.libraryId, original.bindingRevision, "c", "failure", 1, "failed-source")
            }.code,
        )
        assertEquals(
            "INTERVENTION_REQUIRED",
            assertThrows(SourceFailure::class.java) {
                service.search(original.libraryId, original.bindingRevision, "c", "intervention", 1, "human-source")
            }.code,
        )
        val destination = page1.choices.single().manga
        val conflict = library.add(CatalogSnapshot(MangaDetails(destination, emptyList(), "fixture-a"), 1))
        assertEquals(
            "LIBRARY_BINDING_CONFLICT",
            assertThrows(SourceFailure::class.java) {
                service.confirm(original.libraryId, original.bindingRevision, page1.choices.single().id)
            }.code,
        )
        library.removeById(conflict.libraryId)
        val migrated = service.confirm(original.libraryId, original.bindingRevision, page1.choices.single().id)
        assertEquals(original.libraryId, migrated.libraryId)
        assertEquals(original.addedAt, migrated.addedAt)
        assertEquals("Validated destination", migrated.snapshot.details.manga.title)
        assertEquals("b", migrated.canonicalSourceId)
        assertEquals(
            "STALE_LIBRARY_BINDING",
            assertThrows(SourceFailure::class.java) {
                service.confirm(original.libraryId, original.bindingRevision, page2.choices.single().id)
            }.code,
        )
        val stale = service.search(migrated.libraryId, migrated.bindingRevision, "c", "Current", 1, "expire")
        clock += 1000
        assertEquals(
            "MIGRATION_SELECTION_EXPIRED",
            assertThrows(SourceFailure::class.java) {
                service.confirm(migrated.libraryId, migrated.bindingRevision, stale.choices.single().id)
            }.code,
        )
        val removed = service.search(migrated.libraryId, migrated.bindingRevision, "c", "Current", 1, "removed-target")
        storage.removeInstallation("c", "fixture-a")
        assertEquals(
            "MIGRATION_TARGET_UNAVAILABLE",
            assertThrows(SourceFailure::class.java) {
                service.confirm(migrated.libraryId, migrated.bindingRevision, removed.choices.single().id)
            }.code,
        )
        assertEquals(migrated, library.entryById(migrated.libraryId))
    }

    @Test
    fun `a confirmed migration replaces the stored cover only when the destination cover is obtained`() {
        val database = PersistenceFixture(directory.resolve("covers.sqlite"))
        for (source in listOf("a", "b", "c")) database.installFixtureSource(source)
        val queue = BusinessRepositories(database)
        val storage = SourceRepositories(database)
        val library = libraryRepository(database)
        val covers = LibraryCoverService(runtime, library, database.bean<LibraryCoverStore>())
        val original =
            library.add(
                CatalogSnapshot(
                    MangaDetails(Manga(SourceReference("a", "origin", "{}"), "Original", "https://a.test/c.png"), emptyList(), "fixture-a"),
                    10,
                ),
            )
        val first = covers.refresh(original.libraryId)
        val sources =
            SourceService(
                runtime,
                queue,
                MemoryTransientCatalog(),
                queue,
                library = library,
                cacheSettings = queue,
                installations = storage,
            )
        val service = LibraryMigrationService(library, storage, sources, covers = covers)
        destinationCover = "https://b.test/c.png"
        coverFails = true
        val failed = service.search(original.libraryId, original.bindingRevision, "b", "Title", 1, "failed-cover")
        val kept = service.confirm(original.libraryId, original.bindingRevision, failed.choices.single().id)
        assertEquals("b", kept.canonicalSourceId)
        assertEquals(first, covers.stored(original.libraryId))
        coverFails = false
        val next = service.search(kept.libraryId, kept.bindingRevision, "c", "Title", 1, "new-cover")
        service.confirm(kept.libraryId, kept.bindingRevision, next.choices.single().id)
        val replaced = covers.stored(original.libraryId)!!
        assertNotEquals(first.sha256, replaced.sha256)
        assertEquals("c", covers.serve(original.libraryId).open().use { String(it.readAllBytes()) })
    }

    @Test
    fun `unknown entries search all installed sources and cancelled search never publishes a binding`() {
        val database = PersistenceFixture(directory.resolve("cancel.sqlite"))
        database.installFixtureSource("b")
        val queue = BusinessRepositories(database)
        val storage = SourceRepositories(database)
        val library = libraryRepository(database)
        val original =
            library.add(
                CatalogSnapshot(MangaDetails(Manga(SourceReference("removed", "origin", "{}"), "Saved title"), emptyList()), 1),
            )
        database.write {
            val detached =
                ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.libraryId eq original.libraryId }) {
                    it[sourceId] = null
                    it[mangaId] = null
                    it[bindingRevision] = bindingRevision + 1L
                }
            assertEquals(1, detached)
        }
        val detached = library.entryById(original.libraryId)!!
        val sources =
            SourceService(
                runtime,
                queue,
                MemoryTransientCatalog(),
                queue,
                library = library,
                cacheSettings = queue,
                installations = storage,
            )
        val service = LibraryMigrationService(library, storage, sources)
        assertEquals(listOf("b"), service.targets(detached.libraryId).map { it.sourceId })
        Executors.newSingleThreadExecutor().use { executor ->
            val search =
                executor.submit<String> {
                    try {
                        service.search(detached.libraryId, detached.bindingRevision, "b", "blocked", 1, "cancel-me")
                        "UNEXPECTED_SUCCESS"
                    } catch (
                        failure: SourceFailure,
                    ) {
                        failure.code
                    }
                }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            service.cancelSearch("cancel-me")
            assertEquals("CANCELLED", search.get(5, TimeUnit.SECONDS))
        }
        assertEquals(detached, library.entryById(detached.libraryId))
    }
}
