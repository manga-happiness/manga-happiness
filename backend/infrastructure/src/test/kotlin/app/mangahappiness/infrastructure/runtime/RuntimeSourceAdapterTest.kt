package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.models.InitialCookie
import app.mangahappiness.application.models.LocalChapterCandidate
import app.mangahappiness.application.models.LocalWorkCandidate
import app.mangahappiness.application.models.LogFilter
import app.mangahappiness.application.models.SourceIdentity
import app.mangahappiness.application.models.SourceWorkState
import app.mangahappiness.application.models.UpstreamChapterInput
import app.mangahappiness.application.models.UpstreamWorkInput
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.source.Choice
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.json.JsonValues.obj
import app.mangahappiness.infrastructure.json.JsonValues.text
import app.mangahappiness.infrastructure.logging.LogBuffer
import app.mangahappiness.infrastructure.logging.LogBufferAppender
import app.mangahappiness.infrastructure.runtime.client.RunnerWait
import app.mangahappiness.infrastructure.storage.BusinessRepositories
import app.mangahappiness.infrastructure.storage.MemoryTransientCatalog
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.SourceRepositories
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.tables.ChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.MangasTable
import kotlinx.serialization.json.JsonObject
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

@Timeout(60)
@WithPersistence
class RuntimeSourceAdapterTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `library admission keeps one chapter per source id and logs invalid chapter lists`() {
        val database = PersistenceFixture(directory.resolve("business.sqlite"))
        val repository = BusinessRepositories(database)
        val control = Files.writeString(directory.resolve("control.json"), """{"chapterCount":2,"duplicateChapter":true}""")
        val logs = LogBuffer(4L * 1024 * 1024)
        LogBufferAppender.attach(logs).use {
            RunnerHarness(directory.resolve("runner"), SourceRepositories(database), repository).use { harness ->
                harness.install(control = control)
                val service =
                    SourceService(
                        harness.runtime,
                        repository,
                        MemoryTransientCatalog(),
                        repository,
                        library = repository,
                        cacheSettings = repository,
                    )
                val manga = service.search("test.kotlin", 1, "Controlled", emptyMap()).items.single()
                val entry = service.addToLibrary("test.kotlin", manga.reference.id)
                val chapters = entry.snapshot.details.chapters
                assertEquals(listOf("chapter-2", "chapter-1"), chapters.map { it.reference.id })
                assertEquals(listOf("2", "1"), chapters.map { it.name })

                Files.writeString(control, """{"chapterMangaId":"another-work"}""")
                val failure =
                    assertThrows(SourceFailure::class.java) {
                        service.libraryDetails("test.kotlin", manga.reference.id, forceRefresh = true)
                    }
                assertEquals("INVALID_CHAPTER_LIST", failure.code)
                val saved = checkNotNull(repository.entry(entry.identity))
                assertEquals(chapters, saved.snapshot.details.chapters)
            }
            val sourceMessages =
                logs
                    .page(LogFilter(), null, null, 100)
                    .records
                    .filter { it.context["source"] == "test.kotlin" }
                    .map { it.message }
            assertTrue(sourceMessages.any { it.contains("Ignored 1 duplicate chapter entries for work 9007199254740993") })
            assertTrue(sourceMessages.any { it.contains("chapter belongs to another source or work") })
        }
    }

    @Test
    fun `interruption after submission cancels the operation and keeps the runner usable`() {
        val database = PersistenceFixture(directory.resolve("business.sqlite"))
        val control = Files.writeString(directory.resolve("control.json"), """{"holdIdentityUrls":["/manga/held"]}""")
        RunnerHarness(directory.resolve("runner"), SourceRepositories(database), BusinessRepositories(database)).use { harness ->
            harness.install(control = control, identityMode = "online")
            val id = "identity-interrupted"
            val timeout = Duration.ofSeconds(10)
            try {
                assertThrows(InterruptedException::class.java) {
                    harness.client.submitAndAwait(id, timeout, { it.text("state") == "SUCCEEDED" }) {
                        harness.client.submit(
                            id,
                            "test.kotlin",
                            "injected",
                            "upstream-identity",
                            JsonValues.element(
                                mapOf(
                                    "mode" to "online",
                                    "direction" to "toLocal",
                                    "works" to listOf(mapOf("key" to "w", "url" to "/manga/held", "chapters" to emptyList<Any>())),
                                ),
                            ),
                            RunnerWait.BACKGROUND,
                            timeout,
                        )
                        Thread.currentThread().interrupt()
                    }
                }
            } finally {
                Thread.interrupted()
            }
            val cancelled = harness.client.await(id, timeout) { it.text("state") == "CANCELLED" }
            assertEquals("CANCELLED", cancelled?.text("state"))
            assertEquals(
                "Wire round trip",
                harness.runtime
                    .search("test.kotlin", 1, "other request", emptyMap())
                    .items
                    .single()
                    .title,
            )
        }
    }

    @Test
    fun `business use cases call the real runner and keep source references opaque without persisting identity`() {
        run {
            run {
                val database = PersistenceFixture(directory.resolve("business.sqlite"))
                val repository = BusinessRepositories(database)
                val harness = RunnerHarness(directory.resolve("runner"), SourceRepositories(database), repository)
                harness.install()
                val runtime = harness.runtime
                val service =
                    SourceService(
                        runtime,
                        repository,
                        app.mangahappiness.infrastructure.storage
                            .MemoryTransientCatalog(),
                        repository,
                        library = repository,
                        cacheSettings = repository,
                    )
                assertEquals("test.kotlin", service.sources().single().id)
                assertEquals("offline", runtime.sources().single().upstreamIdentity)
                assertEquals(null, runtime.sources().single().capabilities["upstreamIdentity"])
                val local =
                    runtime.toLocal(
                        "test.kotlin",
                        "offline",
                        listOf(
                            UpstreamWorkInput(
                                "w1",
                                "/manga/9007199254740993",
                                "Wire",
                                listOf(UpstreamChapterInput("/chapter/chapter-1"), UpstreamChapterInput("/other/1")),
                            ),
                            UpstreamWorkInput("w2", "https://elsewhere/x"),
                        ),
                        "identity-offline-1",
                    )
                assertEquals(
                    listOf(
                        LocalWorkCandidate(
                            "w1",
                            "9007199254740993",
                            listOf(LocalChapterCandidate("/chapter/chapter-1", "chapter-1"), LocalChapterCandidate("/other/1")),
                        ),
                        LocalWorkCandidate("w2", null, emptyList()),
                    ),
                    local.map { it.copy(reference = null, title = null) },
                )
                val reference = checkNotNull(local.first().reference)
                assertEquals("9007199254740993", reference.id)
                assertTrue(reference.json.contains("\"title\":\"Wire\""))
                assertEquals(
                    "UNSUPPORTED_CAPABILITY",
                    assertThrows(SourceFailure::class.java) {
                        runtime.toLocal("test.kotlin", "online", listOf(UpstreamWorkInput("w", "/manga/1")), "identity-online-1")
                    }.code,
                )
                val filter = service.filters("test.kotlin").single()
                assertEquals("sortBy", filter.id)
                // A choice without a name never fails the filters, which every search of the source loads first.
                assertEquals(listOf(Choice("", ""), Choice("popular", "Popular")), filter.choices)
                assertEquals(false, service.preferences("test.kotlin").single().defaultValue)
                service.savePreferences("test.kotlin", mapOf("alternativeTitlePref" to true))
                assertEquals(
                    "Alternate",
                    service
                        .search("test.kotlin", 1, "Controlled", emptyMap())
                        .items
                        .single()
                        .title,
                )
                service.savePreferences("test.kotlin", mapOf("alternativeTitlePref" to false))
                val manga = service.search("test.kotlin", 1, "Controlled", emptyMap()).items.single()
                assertEquals("9007199254740993", manga.reference.id)
                val details = service.details(manga.reference)
                assertEquals(manga.reference, details.manga.reference)
                assertEquals(null, repository.manga("test.kotlin", manga.reference.id))
                for (index in 1..10) {
                    service.search("test.kotlin", 1, "query-$index", emptyMap())
                    service.details(manga.reference)
                }
                assertEquals(0L, database.persistence.db.read { MangasTable.selectAll().count() })
                assertEquals(0L, database.persistence.db.read { ChaptersTable.selectAll().count() })
                val entry = service.addToLibrary("test.kotlin", manga.reference.id)
                assertEquals(entry, service.addToLibrary("test.kotlin", manga.reference.id))
                assertEquals(0, repository.jobs().size)
                assertEquals(entry, BusinessRepositories(PersistenceFixture(directory.resolve("business.sqlite"))).entry(entry.identity))
                service.removeFromLibrary("test.kotlin", manga.reference.id)
                service.removeFromLibrary("test.kotlin", manga.reference.id)
                assertEquals(emptyList<LibraryEntry>(), service.library())
                val chapter = details.chapters.single()
                assertEquals(
                    "9007199254740993",
                    (JsonValues.parse(chapter.reference.json) as JsonObject)
                        .obj("metadata")
                        ?.obj("opaque")
                        ?.text("identifier"),
                )
                runtime.beginPages(chapter, "business-pages")
                val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
                while (runtime.work("business-pages").state !=
                    SourceWorkState.COMPLETE
                ) {
                    check(System.nanoTime() < deadline)
                    Thread.sleep(10)
                }
                val pages = runtime.pages("business-pages")
                assertEquals(listOf(0, 1), pages.map { it.index })
                assertEquals(
                    "uninterpreted",
                    (JsonValues.parse(pages.first().reference.json) as JsonObject)
                        .obj("metadata")
                        ?.text("opaque"),
                )
                val session = service.refreshState().sessions.single()
                repository.saveIntervention(
                    Intervention(
                        "prior-intervention",
                        "prior-process-session",
                        "test.kotlin",
                        "WAITING_FOR_HUMAN",
                        "READER_VERIFICATION_REQUIRED",
                        listOf("prior-operation"),
                        1,
                        1,
                    ),
                )
                service.refreshState()
                assertEquals("BROWSER_LOST", repository.interventions().single().state)
                val identity =
                    SourceIdentity(
                        "PrivateTestAgent/1",
                        cookies = listOf(InitialCookie("https://fixture.invalid/", "private=identity-not-for-business; Path=/; HttpOnly")),
                    )
                assertFalse(identity.toString().contains("identity-not-for-business"))
                val configured = service.configure(session.id, session.generation, identity)
                assertEquals(2L, configured.generation)
                // A User-Agent of its own skips FlareSolverr, whose cookies only work with its own.
                assertTrue(configured.ownUserAgent)
                assertEquals(
                    "INVALID_PREFERENCE",
                    assertThrows(SourceFailure::class.java) {
                        service.savePreferences(
                            "test.kotlin",
                            mapOf("cookies" to "unknown-secret-input"),
                        )
                    }.code,
                )
                assertEquals(
                    false,
                    BusinessRepositories(
                        PersistenceFixture(directory.resolve("business.sqlite")),
                    ).preferences("test.kotlin")["alternativeTitlePref"],
                )
                val dump = database.persistedBytes()
                assertFalse(dump.contains("PrivateTestAgent"))
                assertFalse(dump.contains("identity-not-for-business"))
                assertFalse(dump.contains("unknown-secret-input"))
                assertEquals(
                    "INVALID_REFERENCE",
                    assertThrows(SourceFailure::class.java) { service.details(manga.reference.copy(id = "other")) }.code,
                )
                harness.close()
            }
        }
    }

    @Test
    fun `retry of a source opens its session in a fresh generation`() {
        val database = PersistenceFixture(directory.resolve("business.sqlite"))
        val repository = BusinessRepositories(database)
        val harness = RunnerHarness(directory.resolve("runner"), SourceRepositories(database), repository)
        try {
            harness.install()
            // No operation ran yet: the generation lists no session for the source.
            assertEquals(emptyList<Any>(), harness.runtime.state().sessions)
            val session = harness.runtime.retrySource("test.kotlin")
            assertEquals("test.kotlin", session.sourceId)
            assertEquals("UNVALIDATED", session.status)
            assertEquals(
                listOf(session.id),
                harness.runtime
                    .state()
                    .sessions
                    .map { it.id },
            )
            assertEquals(
                "SOURCE_UNAVAILABLE",
                assertThrows(SourceFailure::class.java) { harness.runtime.retrySource("not.installed") }.code,
            )
        } finally {
            harness.close()
        }
    }
}
