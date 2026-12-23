package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.ReaderFailure
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.ChapterVerification
import app.mangahappiness.application.models.CopyState
import app.mangahappiness.application.models.OutputImage
import app.mangahappiness.application.models.ReaderImageContent
import app.mangahappiness.application.models.ReaderOrigin
import app.mangahappiness.application.models.Reading
import app.mangahappiness.application.models.RealTimeConversionRuleEdit
import app.mangahappiness.application.models.RealTimeConversionRuleEntry
import app.mangahappiness.application.models.RealTimeConversionSettings
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.models.SourceIdentity
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.models.SourceWork
import app.mangahappiness.application.models.SourceWorkState
import app.mangahappiness.application.services.ReaderService
import app.mangahappiness.application.services.RealTimeImageConversion
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.RealTimeConversionStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaPage
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.image.ImageOriginScope
import app.mangahappiness.domain.models.image.RealTimeConversionRule
import app.mangahappiness.domain.models.image.RealTimeConversionTarget
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceFilter
import app.mangahappiness.domain.models.source.SourcePage
import app.mangahappiness.domain.models.source.SourcePreference
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.domain.models.source.session.SourceSession
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

@WithPersistence
class ReaderServiceTest {
    @TempDir lateinit var directory: Path

    private class Runtime : SourceRuntime {
        val works = ConcurrentHashMap<String, SourceWork>()
        val chapters = ConcurrentHashMap<String, Chapter>()
        val begun = CopyOnWriteArrayList<String>()
        val cancelled = CopyOnWriteArrayList<String>()
        val interventions = CopyOnWriteArrayList<Intervention>()
        var pagesState = SourceWorkState.COMPLETE
        var imageState = SourceWorkState.IMAGE_READY
        var imageType = "image/png"
        var imageBytes = byteArrayOf(1, 2, 3)

        override fun sources() = listOf(SourceDescriptor("toon", "Toon", "pt-br", "1.0.0", emptyMap(), "fixture-a"))

        override fun search(
            sourceId: String,
            page: Int,
            query: String,
            filters: Map<String, Any?>,
        ): MangaPage = error("not used")

        override fun details(reference: SourceReference): MangaDetails = error("details must not be loaded")

        override fun filters(sourceId: String): List<SourceFilter> = emptyList()

        override fun preferences(sourceId: String): List<SourcePreference> = emptyList()

        override fun savePreferences(
            sourceId: String,
            values: Map<String, Any?>,
        ): Map<String, Any?> = values

        override fun configure(
            sessionId: String,
            expectedGeneration: Long,
            identity: SourceIdentity,
        ): SourceSession = error("not used")

        override fun state() = RuntimeState(emptyList(), interventions.toList())

        override fun beginPages(
            chapter: Chapter,
            operationId: String,
        ): SourceWork = error("the reader uses interactive operations")

        override fun beginImage(
            page: SourcePage,
            operationId: String,
            sessionId: String?,
            generation: Long?,
        ): SourceWork = error("the reader uses interactive operations")

        override fun beginReaderPages(
            chapter: Chapter,
            operationId: String,
            sourceRevision: String?,
        ): SourceWork {
            assertEquals("fixture-a", sourceRevision)
            begun += "pages:${chapter.reference.id}"
            chapters[operationId] = chapter
            return tracked(operationId, pagesState)
        }

        override fun beginReaderImage(
            page: SourcePage,
            operationId: String,
            sourceRevision: String?,
        ): SourceWork {
            begun += "image:${page.reference.id}"
            return tracked(operationId, imageState)
        }

        private fun tracked(
            operationId: String,
            state: SourceWorkState,
        ): SourceWork =
            SourceWork(operationId, state, "toon", 1, if (state == SourceWorkState.WAITING) "int-1" else null).also {
                works[operationId] = it
            }

        override fun work(operationId: String): SourceWork = works[operationId] ?: SourceWork(operationId, SourceWorkState.LOST, "", 0)

        override fun pages(operationId: String): List<SourcePage> {
            val chapter = chapters.getValue(operationId)
            return (0..1).map {
                SourcePage(
                    SourceReference("toon", "${chapter.reference.id}:$it", """{"p":$it}"""),
                    chapter.reference.id,
                    it,
                )
            }
        }

        override fun image(operationId: String) = SourceImage(imageType, imageBytes.size.toLong(), ByteArrayInputStream(imageBytes))

        override fun cancel(operationId: String) {
            cancelled += operationId
            works.computeIfPresent(operationId) { _, work -> work.copy(state = SourceWorkState.CANCELLED) }
        }

        fun settle(state: SourceWorkState) = works.replaceAll { _, work -> work.copy(state = state) }
    }

    private class Outputs : ChapterOutputReader {
        val valid = mutableSetOf<String>()

        /** Stored images (type and bytes) listed instead of the two default PNG entries. */
        @Volatile var stored: List<Pair<String, ByteArray>>? = null

        /** Contents opened and not closed yet. */
        val unclosed = AtomicInteger()

        override fun images(chapter: DownloadedChapter): List<OutputImage>? {
            if (chapter.id !in valid) return null
            val stored =
                stored ?: return listOf(
                    OutputImage(0, 1, 10, 20, "image/png", "a".repeat(64)),
                    OutputImage(0, 2, 10, 20, "image/png", "b".repeat(64)),
                )
            return stored.mapIndexed { index, (type, bytes) ->
                val (width, height) = checkNotNull(ImageHeaders.dimensions(bytes))
                OutputImage(index, 1, width, height, type, DownloadedOutputs.sha256(bytes))
            }
        }

        override fun open(
            chapter: DownloadedChapter,
            index: Int,
        ): ReaderImageContent? {
            if (chapter.id !in valid) return null
            val stored = stored
            val (type, bytes) = stored?.getOrNull(index) ?: ("image/png" to byteArrayOf(index.toByte()))
            val checksum = if (stored == null) "a".repeat(64) else DownloadedOutputs.sha256(bytes)
            unclosed.incrementAndGet()
            val input =
                object : FilterInputStream(ByteArrayInputStream(bytes)) {
                    private val closed = AtomicBoolean()

                    override fun close() {
                        if (closed.compareAndSet(false, true)) unclosed.decrementAndGet()
                    }
                }
            return ReaderImageContent(type, bytes.size.toLong(), checksum, input)
        }

        override fun verify(chapter: DownloadedChapter): ChapterVerification = error("not checked")

        override fun inspect(chapter: DownloadedChapter): CopyState = error("not checked")
    }

    /** The saved real-time conversion rules, read by [conversion] until it is invalidated. */
    private class Rules(
        @Volatile var settings: RealTimeConversionSettings = RealTimeConversionSettings(0, 2, emptyList()),
    ) : RealTimeConversionStore {
        override fun settings(): RealTimeConversionSettings = settings

        override fun replace(
            expectedRevision: Long,
            rules: List<RealTimeConversionRuleEdit>,
            slots: Int,
            convertOpdsArchives: Boolean?,
        ): RealTimeConversionSettings = error("The reader never saves rules")
    }

    private inner class Context(
        installed: Boolean = true,
        /** The image engine of the real-time conversion; without one the reader converts nothing. */
        val engine: FakeImageEngine? = null,
    ) {
        val database =
            PersistenceFixture(directory.resolve("reader-${counter.incrementAndGet()}.sqlite")).also {
                if (installed) it.installFixtureSource("toon")
            }
        val repositories = BusinessRepositories(database)
        val jobs = CopyOnWriteArrayList<DownloadJob>()
        val queue: QueueStore =
            object : QueueStore by repositories {
                override fun jobs() = jobs.toList()

                override fun job(id: String) = jobs.firstOrNull { it.id == id }
            }
        val runtime = Runtime()
        val outputs = Outputs()
        val openings = CopyOnWriteArrayList<Pair<Reading, Long>>()
        val library = libraryRepository(database)
        var clock = 1_000L
        val sources =
            SourceService(
                runtime,
                repositories,
                MemoryTransientCatalog(),
                queue,
                library = library,
                cacheSettings = repositories,
                installations = SourceRepositories(database),
            )
        private val ids = AtomicInteger()

        /** How the reader waits between polls of a running operation. */
        @Volatile var pause: (Long) -> Unit = {}
        val rules = Rules()
        val conversions: Path = directory.resolve("conversions-${counter.get()}")
        val conversion =
            engine?.let {
                RealTimeImageConversion(
                    rules,
                    testWriter(it),
                    HeaderImageInspector(),
                    LocalRealTimeConversionFiles(conversions).also { files -> files.prepare() },
                    RecordingWorkLog(),
                    processors = { 4 },
                )
            }

        /** Saves [rules] with at most [slots] conversions at a time, as the administration does. */
        fun save(
            vararg rules: RealTimeConversionRule,
            slots: Int = 2,
        ) {
            val revision = this.rules.settings.revision + 1
            this.rules.settings =
                RealTimeConversionSettings(
                    revision,
                    slots,
                    rules.mapIndexed {
                        index,
                        rule,
                        ->
                        RealTimeConversionRuleEntry("rule-$index", 1, rule)
                    },
                )
            checkNotNull(conversion).invalidate()
        }

        /** The files left in the conversion folder. */
        fun leftovers(): List<String> = Files.list(conversions).use { files -> files.map { it.fileName.toString() }.toList() }

        val reader =
            ReaderService(
                queue,
                repositories,
                outputs,
                MemoryReadingStore({ clock }),
                sources,
                runtime,
                library,
                repositories,
                catalog = repositories,
                opened = { reading, ttl -> openings.add(reading to ttl) },
                newId = { "id-${ids.incrementAndGet()}" },
                sleep = { pause(it) },
                conversion = conversion,
            )

        fun job(
            id: String,
            chapterId: String = "c2",
            updatedAt: Long = 10,
            removed: Boolean = false,
        ) = DownloadJob(
            id,
            "toon",
            "42",
            chapterId,
            "Work",
            "Chapter $chapterId",
            SourceReference("toon", chapterId, """{"id":"$chapterId"}"""),
            OutputOptions(true, true, 4096),
            JobStatus.COMPLETED,
            1,
            updatedAt,
        ).also {
            jobs += it
            // The completion registers the downloaded chapter; one whose files were removed has none.
            if (!removed) {
                repositories.register(
                    DownloadedOutputs.chapter(
                        id,
                        "library/manga-work-12345678/chapter-c-$id.cbz",
                        chapterId,
                        createdAt = updatedAt,
                        sourceId = "toon",
                        mangaId = "42",
                    ),
                )
            }
        }
    }

    @Test
    fun `downloaded and online openings both report their image count and reading TTL`() {
        val context = Context()
        context.library.add(snapshot())
        context.job("downloaded", chapterId = "c2").also { context.outputs.valid += it.id }
        val downloaded = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR)
        val online = context.reader.open("ana", "toon", "42", "c1", UserRole.CURATOR)
        assertEquals(listOf(ReaderOrigin.DOWNLOADED, ReaderOrigin.ONLINE), context.openings.map { it.first.origin })
        assertEquals(listOf(downloaded.images.size, online.images.size), context.openings.map { it.first.imageCount })
        assertEquals(listOf(30 * 60_000L, 30 * 60_000L), context.openings.map { it.second })
    }

    private val counter = AtomicInteger()

    private fun chapter(
        id: String,
        number: String?,
        commentsUrl: String? = null,
    ) = Chapter(SourceReference("toon", id, """{"id":"$id"}"""), "42", "Chapter $id", number, commentsUrl = commentsUrl)

    private fun comments(id: String) = "https://toon.test/comments/$id"

    /** Sources list newest first: c3, c2, c1. */
    private fun snapshot() =
        CatalogSnapshot(
            MangaDetails(
                Manga(SourceReference("toon", "42", """{"id":"42"}"""), "Work"),
                listOf(chapter("c3", "3"), chapter("c2", "2"), chapter("c1", "1")),
                "fixture-a",
            ),
            100,
        )

    @Test
    fun `a downloaded chapter is read from its output without the source and never names the job`() {
        val context = Context(installed = false)
        context.job("job-old", updatedAt = 5).also { context.outputs.valid += it.id }
        // The newer download replaced the older one: the chapter has one downloaded chapter.
        context.job("job-new", updatedAt = 9).also { context.outputs.valid += it.id }
        assertNull(context.repositories.downloaded("job-old"))
        val opened = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR)
        assertEquals(ReaderOrigin.DOWNLOADED, opened.origin)
        assertEquals(listOf(0 to 1, 0 to 2), opened.images.map { it.sourcePage to it.part })
        assertEquals(listOf(10 to 20, 10 to 20), opened.images.map { it.width to it.height })
        assertFalse(opened.readingId.contains("job"))
        assertFalse(opened.toString().contains("job-new"))
        assertTrue(context.runtime.begun.isEmpty())
        context.reader
            .image(
                "ana",
                opened.readingId,
                1,
                UserRole.CURATOR,
            ).use { assertArrayEquals(byteArrayOf(1), it.input.readAllBytes()) }
        // The same user opening the same output again keeps the reading id, so cached images are reused.
        assertEquals(opened.readingId, context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR).readingId)
        assertEquals(
            ReaderFailure.READING_EXPIRED,
            assertThrows<ReaderFailure> {
                context.reader.image("bia", opened.readingId, 0, UserRole.CURATOR)
            }.code,
        )
        assertEquals(
            ReaderFailure.IMAGE_NOT_FOUND,
            assertThrows<ReaderFailure> {
                context.reader.image("ana", opened.readingId, 2, UserRole.CURATOR)
            }.code,
        )
    }

    @Test
    fun `nothing to read from is reported without requesting pages`() {
        val context = Context(installed = false)
        context.job("job-removed", removed = true)
        val failure = assertThrows<ReaderFailure> { context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR) }
        assertEquals(ReaderFailure.CHAPTER_UNAVAILABLE, failure.code)
        assertEquals("SOURCE_UNAVAILABLE", failure.reason)
        assertTrue(context.runtime.begun.isEmpty())
        val unknown = assertThrows<ReaderFailure> { Context().reader.open("ana", "toon", "42", "c2", UserRole.CURATOR) }
        assertEquals("CATALOG_EXPIRED", unknown.reason)
    }

    @Test
    fun `removed files are read online with interactive operations that create no job`() {
        val context = Context()
        context.job("job-removed", removed = true)
        val opened = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR)
        assertEquals(ReaderOrigin.ONLINE, opened.origin)
        assertEquals("Chapter c2", opened.chapter.name)
        assertEquals(listOf(0, 1), opened.images.map { it.sourcePage })
        assertNull(opened.images.first().width)
        assertEquals(listOf("pages:c2"), context.runtime.begun)
        context.reader.image("ana", opened.readingId, 1, UserRole.CURATOR).use { image ->
            assertNull(image.checksum)
            assertArrayEquals(byteArrayOf(1, 2, 3), image.input.readAllBytes())
        }
        assertEquals(listOf("pages:c2", "image:c2:1"), context.runtime.begun)
        assertEquals(1, context.jobs.size)
    }

    @Test
    fun `leaving during an online image cancels its transfer and challenge pages are not images`() {
        val context = Context()
        context.library.add(snapshot())
        val opened = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR)
        val image = context.reader.image("ana", opened.readingId, 0, UserRole.CURATOR)
        image.cancel()
        assertEquals(1, context.runtime.cancelled.size)
        context.runtime.imageType = "text/html"
        assertEquals(
            ReaderFailure.INVALID_IMAGE,
            assertThrows<ReaderFailure> {
                context.reader.image("ana", opened.readingId, 1, UserRole.CURATOR)
            }.code,
        )
        context.runtime.imageType = "image/png"
        context.runtime.imageBytes = "  <html>challenge</html>".toByteArray()
        assertEquals(
            ReaderFailure.INVALID_IMAGE,
            assertThrows<ReaderFailure> {
                context.reader.image("ana", opened.readingId, 1, UserRole.CURATOR)
            }.code,
        )
        assertEquals(3, context.runtime.cancelled.size)
    }

    @Test
    fun `interrupting the wait for an online image cancels its operation`() {
        val context = Context()
        context.library.add(snapshot())
        val opened = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR)
        context.runtime.imageState = SourceWorkState.RUNNING
        context.pause = { throw InterruptedException() }
        assertThrows<InterruptedException> { context.reader.image("ana", opened.readingId, 0, UserRole.CURATOR) }
        val operation =
            context.runtime.works
                .filterValues { it.state != SourceWorkState.COMPLETE }
                .keys
                .single()
        assertEquals(listOf(operation), context.runtime.cancelled)
        // Asking again starts a new operation instead of reusing the cancelled one.
        context.pause = {}
        context.runtime.imageState = SourceWorkState.IMAGE_READY
        context.reader
            .image(
                "ana",
                opened.readingId,
                0,
                UserRole.CURATOR,
            ).use { assertArrayEquals(byteArrayOf(1, 2, 3), it.input.readAllBytes()) }
        assertEquals(listOf("pages:c2", "image:c2:0", "image:c2:0"), context.runtime.begun)
    }

    @Test
    fun `disconnecting as the page list enters human verification leaves it waiting`() {
        val context = Context()
        context.library.add(snapshot())
        context.runtime.pagesState = SourceWorkState.RUNNING
        context.pause = {
            context.runtime.works.replaceAll { _, work -> work.copy(state = SourceWorkState.WAITING, interventionId = "int-1") }
            throw InterruptedException()
        }

        assertThrows<InterruptedException> { context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR, "1".repeat(32)) }

        assertTrue(context.runtime.cancelled.isEmpty())
    }

    @Test
    fun `an abandoned online image is cancelled before it is ready, only by its reader`() {
        val context = Context()
        context.library.add(snapshot())
        val opened = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR)
        context.runtime.imageState = SourceWorkState.RUNNING
        context.pause = { Thread.sleep(it) }
        val failure = AtomicReference<Throwable>()
        val waiting =
            Thread.ofVirtual().start {
                failure.set(
                    runCatching { context.reader.image("ana", opened.readingId, 1, UserRole.CURATOR) }.exceptionOrNull(),
                )
            }
        while (context.runtime.begun.size < 2) Thread.sleep(5)
        // Someone else's request, another image and an unknown reading change nothing.
        context.reader.abandonImage("bia", opened.readingId, 1)
        context.reader.abandonImage("ana", opened.readingId, 0)
        context.reader.abandonImage("ana", "unknown", 1)
        assertTrue(context.runtime.cancelled.isEmpty())
        context.reader.abandonImage("ana", opened.readingId, 1)
        waiting.join(10_000)
        assertFalse(waiting.isAlive)
        assertEquals(1, context.runtime.cancelled.size)
        assertTrue(failure.get() is SourceFailure)
        // The transfer of a ready image can still be abandoned until it ends.
        context.runtime.imageState = SourceWorkState.IMAGE_READY
        val image = context.reader.image("ana", opened.readingId, 1, UserRole.CURATOR)
        context.reader.abandonImage("ana", opened.readingId, 1)
        assertEquals(2, context.runtime.cancelled.size)
        image.close()
        context.reader.abandonImage("ana", opened.readingId, 1)
        assertEquals(2, context.runtime.cancelled.size)
    }

    @Test
    fun `online readings expire after the details TTL and belong to their user`() {
        val context = Context()
        context.library.add(snapshot())
        val opened = context.reader.open("ana", "toon", "42", "c1", UserRole.CURATOR)
        assertEquals(
            ReaderFailure.READING_EXPIRED,
            assertThrows<ReaderFailure> {
                context.reader.image("bia", opened.readingId, 0, UserRole.CURATOR)
            }.code,
        )
        context.clock += 29 * 60_000
        context.reader.image("ana", opened.readingId, 0, UserRole.CURATOR).close()
        context.clock += 29 * 60_000
        context.reader.image("ana", opened.readingId, 0, UserRole.CURATOR).close()
        context.clock += 31 * 60_000
        assertEquals(
            ReaderFailure.READING_EXPIRED,
            assertThrows<ReaderFailure> {
                context.reader.image("ana", opened.readingId, 0, UserRole.CURATOR)
            }.code,
        )
        // Asking again gives a new reading of the same chapter.
        assertEquals(
            2,
            context.reader
                .open("ana", "toon", "42", "c1", UserRole.CURATOR)
                .images.size,
        )
    }

    @Test
    fun `neighbours follow the reading order with their origin`() {
        val context = Context()
        context.library.add(snapshot())
        context.job("job-c3", chapterId = "c3").also { context.outputs.valid += it.id }
        val middle = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR)
        assertEquals("c1", middle.previous?.chapterId)
        assertEquals(ReaderOrigin.ONLINE, middle.previous?.origin)
        assertEquals("c3", middle.next?.chapterId)
        assertEquals(ReaderOrigin.DOWNLOADED, middle.next?.origin)
        assertEquals("Work", middle.workTitle)
        assertEquals(
            context.library
                .library()
                .single()
                .libraryId,
            middle.libraryId,
        )
        val last = context.reader.open("ana", "toon", "42", "c3", UserRole.CURATOR)
        assertNull(last.next)
        assertEquals(ReaderOrigin.DOWNLOADED, last.origin)
    }

    @Test
    fun `the current version opens from a download of a previous version without contacting any source`() {
        val context = Context(installed = false)
        val entry = context.library.add(snapshot())
        // The source changed the ID of chapter 2: the new ID replaces the old one as a repost.
        val changed =
            CatalogSnapshot(
                MangaDetails(
                    entry.snapshot.details.manga,
                    listOf(chapter("c3", "3"), chapter("obra/c2", "2"), chapter("c1", "1")),
                ),
                200,
            )
        assertTrue(context.library.refreshSnapshot(entry.identity, entry.membershipRevision, changed).published)
        val key = checkNotNull(context.library.entryById(entry.libraryId)).chapter("obra/c2")?.key
        assertEquals(key, checkNotNull(context.library.entryById(entry.libraryId)).chapter("c2")?.key)
        // Downloaded under the previous ID, before the keys existed.
        context.job("job-previous").also { context.outputs.valid += it.id }

        val opened = context.reader.open("ana", "toon", "42", "obra/c2", UserRole.CURATOR)
        assertEquals(ReaderOrigin.DOWNLOADED, opened.origin)
        assertEquals("obra/c2", opened.chapter.chapterId)
        assertEquals("Chapter obra/c2", opened.chapter.name)
        assertEquals(2, opened.images.size)
        assertTrue(context.runtime.begun.isEmpty())
        // The neighbour that points at it also reads it from the download.
        context.job("job-c3", chapterId = "c3").also { context.outputs.valid += it.id }
        assertEquals(
            ReaderOrigin.DOWNLOADED,
            context.reader
                .open("ana", "toon", "42", "c3", UserRole.CURATOR)
                .previous
                ?.origin,
        )
        assertTrue(context.runtime.begun.isEmpty())
    }

    @Test
    fun `a downloaded chapter carries its stored comments link while the source is unavailable`() {
        val context = Context(installed = false)
        context.library.add(
            CatalogSnapshot(
                MangaDetails(
                    Manga(SourceReference("toon", "42", """{"id":"42"}"""), "Work"),
                    listOf(chapter("c3", "3", "https://user:pw@toon.test/c3"), chapter("c2", "2", comments("c2")), chapter("c1", "1")),
                ),
                100,
            ),
        )
        listOf("c1", "c2", "c3").forEach { id -> context.job("job-$id", chapterId = id).also { context.outputs.valid += it.id } }

        val opened = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR)
        assertEquals(ReaderOrigin.DOWNLOADED, opened.origin)
        assertEquals(comments("c2"), opened.commentsUrl)
        // Chapters without a link, or with an unsafe one, stay readable without it.
        assertNull(context.reader.open("ana", "toon", "42", "c1", UserRole.CURATOR).commentsUrl)
        val unsafe = context.reader.open("ana", "toon", "42", "c3", UserRole.CURATOR)
        assertNull(unsafe.commentsUrl)
        assertEquals(2, unsafe.images.size)
        assertTrue(context.runtime.begun.isEmpty())
    }

    @Test
    fun `the comments link follows the requested chapter when its files came from another version`() {
        val context = Context(installed = false)
        val entry = context.library.add(snapshot())
        val changed =
            CatalogSnapshot(
                MangaDetails(
                    entry.snapshot.details.manga,
                    listOf(chapter("c3", "3"), chapter("obra/c2", "2", comments("obra/c2")), chapter("c1", "1")),
                ),
                200,
            )
        assertTrue(context.library.refreshSnapshot(entry.identity, entry.membershipRevision, changed).published)
        context.job("job-previous").also { context.outputs.valid += it.id }

        val opened = context.reader.open("ana", "toon", "42", "obra/c2", UserRole.CURATOR)
        assertEquals(ReaderOrigin.DOWNLOADED, opened.origin)
        assertEquals(comments("obra/c2"), opened.commentsUrl)
    }

    @Test
    fun `online readings carry the listed link and downloads fall back to the stored catalog`() {
        val context = Context()
        val manga = Manga(SourceReference("toon", "42", """{"id":"42"}"""), "Work")
        context.library.add(CatalogSnapshot(MangaDetails(manga, listOf(chapter("c2", "2", comments("c2")), chapter("c1", "1"))), 100))
        val online = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR)
        assertEquals(ReaderOrigin.ONLINE, online.origin)
        assertEquals(comments("c2"), online.commentsUrl)
        assertNull(context.reader.open("ana", "toon", "42", "c1", UserRole.CURATOR).commentsUrl)

        // A download of a work outside the library reads the link from the stored catalog.
        val outside = Context(installed = false)
        outside.repositories.saveDetails(MangaDetails(manga, listOf(chapter("c2", "2", comments("c2")))))
        outside.job("job-c2").also { outside.outputs.valid += it.id }
        assertEquals(comments("c2"), outside.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR).commentsUrl)
    }

    @Test
    fun `detached works use their stored chapters and report neighbours that cannot be read`() {
        val context = Context(installed = false)
        val entry = context.library.add(snapshot())
        context.database.bind(entry.libraryId, null, null)
        context.job("job-c2").also { context.outputs.valid += it.id }
        val opened = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR)
        assertEquals(entry.libraryId, opened.libraryId)
        assertNull(opened.previous?.origin)
        assertEquals("SOURCE_UNAVAILABLE", opened.previous?.unavailableReason)
        assertEquals("SOURCE_UNAVAILABLE", opened.next?.unavailableReason)
    }

    @Test
    fun `a verification exposes only its id, state and expiry and the request continues once resolved`() {
        val context = Context()
        context.library.add(snapshot())
        context.runtime.pagesState = SourceWorkState.WAITING
        context.runtime.interventions +=
            Intervention("int-1", "session", "toon", "WAITING_FOR_HUMAN", "challenge", emptyList(), 1, 1, true, expiresAt = 5_000)
        val failure = assertThrows<ReaderFailure> { context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR) }
        assertEquals(ReaderFailure.VERIFICATION_REQUIRED, failure.code)
        assertEquals("int-1", failure.verification?.id)
        assertEquals("WAITING_FOR_HUMAN", failure.verification?.state)
        assertEquals(5_000L, failure.verification?.expiresAt)
        assertEquals("WAITING_FOR_HUMAN", context.reader.verification("ana", "int-1").state)
        assertEquals(ReaderFailure.VERIFICATION_NOT_FOUND, assertThrows<ReaderFailure> { context.reader.verification("bia", "int-1") }.code)

        // Resolution: asking again continues the same operation instead of starting another one.
        context.runtime.interventions[0] = context.runtime.interventions[0].copy(state = "RESOLVED")
        context.runtime.settle(SourceWorkState.COMPLETE)
        assertEquals("RESOLVED", context.reader.verification("ana", "int-1").state)
        assertEquals(ReaderOrigin.ONLINE, context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR).origin)
        assertEquals(listOf("pages:c2"), context.runtime.begun)
    }

    @Test
    fun `closing a visit keeps the page verification available but closes the visit`() {
        val context = Context()
        context.library.add(snapshot())
        context.runtime.pagesState = SourceWorkState.WAITING
        context.runtime.interventions +=
            Intervention("int-1", "session", "toon", "WAITING_FOR_HUMAN", "CHALLENGE", emptyList(), 1, 1, true, expiresAt = 5_000)
        val visit = "1".repeat(32)
        val failure = assertThrows<ReaderFailure> { context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR, visit) }
        assertEquals(ReaderFailure.VERIFICATION_REQUIRED, failure.code)

        context.reader.closeVisit("ana", visit)
        assertTrue(context.runtime.cancelled.isEmpty())
        assertEquals("WAITING_FOR_HUMAN", context.reader.verification("ana", "int-1").state)
        assertEquals(
            ReaderFailure.READING_EXPIRED,
            assertThrows<ReaderFailure> { context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR, visit) }.code,
        )
        assertEquals(listOf("pages:c2"), context.runtime.begun)
    }

    @Test
    fun `closing the reader keeps the image that needs verification but cancels a normal image in the same visit`() {
        val context = Context()
        context.library.add(snapshot())
        val visit = "1".repeat(32)
        val reading = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR, visit)
        context.reader.image("ana", reading.readingId, 0, UserRole.CURATOR).use {
            val operations = context.runtime.works.values
            val transfer = operations.single { it.state == SourceWorkState.IMAGE_READY }
            context.runtime.imageState = SourceWorkState.WAITING
            val failure = assertThrows<ReaderFailure> { context.reader.image("ana", reading.readingId, 1, UserRole.CURATOR) }
            assertEquals(ReaderFailure.VERIFICATION_REQUIRED, failure.code)
            val waiting = operations.single { it.state == SourceWorkState.WAITING }

            context.reader.closeVisit("ana", visit)
            assertEquals(listOf(transfer.id), context.runtime.cancelled)
            assertEquals(SourceWorkState.WAITING, context.runtime.work(waiting.id).state)
            assertEquals(
                ReaderFailure.READING_EXPIRED,
                assertThrows<ReaderFailure> { context.reader.image("ana", reading.readingId, 1, UserRole.CURATOR) }.code,
            )
        }
    }

    @Test
    fun `an expired verification fails the request and only a new request tries again`() {
        val context = Context()
        context.library.add(snapshot())
        context.runtime.pagesState = SourceWorkState.WAITING
        assertThrows<ReaderFailure> { context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR) }
        context.runtime.works.replaceAll { _, work -> work.copy(state = SourceWorkState.FAILED, errorCode = "TIMEOUT") }
        context.runtime.pagesState = SourceWorkState.COMPLETE
        assertEquals(1, context.runtime.begun.size)
        assertEquals(ReaderOrigin.ONLINE, context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR).origin)
        assertEquals(2, context.runtime.begun.size)
        context.runtime.pagesState = SourceWorkState.FAILED
        assertEquals("SOURCE_FAILED", assertThrows<SourceFailure> { context.reader.open("ana", "toon", "42", "c1", UserRole.CURATOR) }.code)
    }

    @Test
    fun `variants of one chapter number are one chapter among the neighbours`() {
        val context = Context(installed = false)
        val variants =
            CatalogSnapshot(
                MangaDetails(
                    Manga(SourceReference("toon", "42", """{"id":"42"}"""), "Work"),
                    listOf(chapter("c225", "225"), chapter("c224v2", "224"), chapter("c224", "224"), chapter("c223", "223")),
                    "fixture-a",
                ),
                100,
            )
        context.library.add(variants)
        listOf("c223", "c224", "c224v2", "c225").forEach { id ->
            context.job("job-$id", chapterId = id).also {
                context.outputs.valid +=
                    it.id
            }
        }

        val first = context.reader.open("ana", "toon", "42", "c223", UserRole.CURATOR)
        assertEquals("c224v2", first.next?.chapterId)
        val latest = context.reader.open("ana", "toon", "42", "c224v2", UserRole.CURATOR)
        assertEquals(listOf("c223", "c225"), listOf(latest.previous?.chapterId, latest.next?.chapterId))
        // The other variant, whose files this one replaced, reads them while the source cannot give its own.
        val other = context.reader.open("ana", "toon", "42", "c224", UserRole.CURATOR)
        assertEquals(ReaderOrigin.DOWNLOADED to latest.readingId, other.origin to other.readingId)
        assertEquals(listOf("c223", "c225"), listOf(other.previous?.chapterId, other.next?.chapterId))
        assertTrue(context.runtime.begun.isEmpty())
    }

    private fun converting(
        encoding: ImageEncoding,
        sources: Set<ImageFormat> = ImageConversionTarget.ALL_SOURCE_FORMATS,
        consumers: Set<ImageConsumer> = setOf(ImageConsumer.WEB_READER),
        origin: ImageOriginScope = ImageOriginScope.ALL,
    ) = RealTimeConversionRule(true, consumers, origin, RealTimeConversionTarget.Convert(ImageConversionTarget(encoding, sources)))

    private fun resource(name: String): ByteArray = javaClass.getResourceAsStream("/images/$name")!!.use { it.readBytes() }

    @Test
    fun `without a rule for the web reader a downloaded image keeps its bytes, type, tag and reading id`() {
        val engine = FakeImageEngine()
        val context = Context(installed = false, engine = engine)
        context.job("job-c2").also { context.outputs.valid += it.id }
        val webp = TestImages.webpHeader(10, 14)
        context.outputs.stored = listOf("image/webp" to webp, "image/webp" to TestImages.webpHeader(12, 16))
        val opened = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR)
        assertEquals(listOf("image/webp", "image/webp"), opened.images.map { it.contentType })
        assertEquals(listOf(10 to 14, 12 to 16), opened.images.map { it.width to it.height })
        context.reader.image("ana", opened.readingId, 0, UserRole.CURATOR).use { image ->
            assertEquals("image/webp", image.contentType)
            assertEquals(DownloadedOutputs.sha256(webp), image.checksum)
            assertEquals("", image.encodingToken)
            assertArrayEquals(webp, image.input.readAllBytes())
        }
        // A rule for another consumer changes nothing for the web reader, its reading id included.
        context.save(converting(ImageEncoding.Jpeg(90), consumers = setOf(ImageConsumer.READING_API)))
        assertEquals(opened.readingId, context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR).readingId)
        // An image the client holds is checked and closed, never served again.
        val held =
            context.reader.imageUnlessHeld("ana", opened.readingId, 0, UserRole.CURATOR) { checksum, token ->
                checksum == DownloadedOutputs.sha256(webp) && token == ""
            }
        assertNull(held)
        assertEquals(0, context.outputs.unclosed.get())
        assertTrue(engine.renders.isEmpty())
        assertEquals(emptyList<String>(), context.leftovers())
    }

    @Test
    fun `a WebP to JPEG rule serves downloaded WebP pages as JPEG under a new reading id and tag, the stored bytes untouched`() {
        val engine = FakeImageEngine()
        val context = Context(installed = false, engine = engine)
        context.job("job-c2").also { context.outputs.valid += it.id }
        val webp = TestImages.webpHeader(10, 14)
        val png = TestImages.png(8, 12)
        context.outputs.stored = listOf("image/webp" to webp, "image/png" to png)
        val before = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR).readingId

        context.save(converting(ImageEncoding.Jpeg(90), setOf(ImageFormat.WEBP)))
        val opened = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR)
        assertNotEquals(before, opened.readingId)
        // Announced without converting: the PNG page is outside the filter, and the sizes stay the stored ones.
        assertEquals(listOf("image/jpeg", "image/png"), opened.images.map { it.contentType })
        assertEquals(listOf(10 to 14, 8 to 12), opened.images.map { it.width to it.height })
        assertTrue(engine.renders.isEmpty())
        context.reader.image("ana", opened.readingId, 0, UserRole.CURATOR).use { image ->
            assertEquals("image/jpeg", image.contentType)
            assertEquals("jpeg90", image.encodingToken)
            assertEquals(DownloadedOutputs.sha256(webp), image.checksum)
            val bytes = image.input.readAllBytes()
            assertEquals(image.contentLength, bytes.size.toLong())
            assertEquals("jpg" to (10 to 14), ImageHeaders.detect(bytes) to ImageHeaders.dimensions(bytes))
        }
        context.reader.image("ana", opened.readingId, 1, UserRole.CURATOR).use { image ->
            assertEquals("image/png", image.contentType)
            assertEquals("", image.encodingToken)
            assertArrayEquals(png, image.input.readAllBytes())
        }
        assertEquals(1, engine.renders.size)
        assertArrayEquals(TestImages.webpHeader(10, 14), context.outputs.stored!![0].second)
        assertEquals(0, context.outputs.unclosed.get())
        assertEquals(emptyList<String>(), context.leftovers())

        // The client holding the JPEG gets nothing converted; one holding the WebP gets the JPEG.
        val checksum = DownloadedOutputs.sha256(webp)
        assertNull(context.reader.imageUnlessHeld("ana", opened.readingId, 0, UserRole.CURATOR) { c, t -> c == checksum && t == "jpeg90" })
        assertEquals(1, engine.renders.size)
        context.reader
            .imageUnlessHeld("ana", opened.readingId, 0, UserRole.CURATOR) { c, t -> c == checksum && t == "" }
            .use { assertEquals("image/jpeg", it?.contentType) }
        assertEquals(2, engine.renders.size)

        // Another target changes the reading id again; without the rule it is the first one.
        context.save(converting(ImageEncoding.Jpeg(80), setOf(ImageFormat.WEBP)))
        val other = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR).readingId
        assertEquals(3, setOf(before, opened.readingId, other).size)
        context.save()
        assertEquals(before, context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR).readingId)
        assertEquals(0, context.outputs.unclosed.get())
        assertEquals(emptyList<String>(), context.leftovers())
    }

    @Test
    fun `an online AVIF page converted to JPEG leaves nothing on disk and challenge pages never reach the conversion`() {
        val engine = FakeImageEngine()
        val context = Context(engine = engine)
        context.library.add(snapshot())
        context.save(converting(ImageEncoding.Jpeg(85), origin = ImageOriginScope.ONLINE_ONLY))
        context.runtime.imageType = "image/avif"
        context.runtime.imageBytes = resource("tall.avif")
        val opened = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR)
        assertEquals(ReaderOrigin.ONLINE, opened.origin)
        context.reader.image("ana", opened.readingId, 0, UserRole.CURATOR).use { image ->
            assertEquals("image/jpeg", image.contentType)
            assertEquals("jpeg85", image.encodingToken)
            assertNull(image.checksum)
            val bytes = image.input.readAllBytes()
            assertEquals(image.contentLength, bytes.size.toLong())
            assertEquals("jpg" to (10 to 60), ImageHeaders.detect(bytes) to ImageHeaders.dimensions(bytes))
        }
        assertEquals(emptyList<String>(), context.leftovers())
        // The transfer ended: nothing to cancel, now or once abandoned.
        context.reader.abandonImage("ana", opened.readingId, 0)
        assertTrue(context.runtime.cancelled.isEmpty())
        context.runtime.imageBytes = "<html>challenge</html>".toByteArray()
        assertEquals(
            ReaderFailure.INVALID_IMAGE,
            assertThrows<ReaderFailure> { context.reader.image("ana", opened.readingId, 1, UserRole.CURATOR) }.code,
        )
        assertEquals(1, engine.renders.size)
        assertEquals(emptyList<String>(), context.leftovers())
    }

    @Test
    fun `leaving an online image while its conversion waits or runs stops it and leaves no file`() {
        val hold = AtomicBoolean(true)
        val started = CountDownLatch(1)
        val engine =
            FakeImageEngine { _, _ ->
                started.countDown()
                while (hold.get() && !Thread.currentThread().isInterrupted) LockSupport.parkNanos(1_000_000)
            }
        val context = Context(engine = engine)
        context.library.add(snapshot())
        context.save(converting(ImageEncoding.Jpeg(85)), slots = 1)
        context.runtime.imageType = "image/webp"
        context.runtime.imageBytes = TestImages.webpHeader(10, 14)
        val opened = context.reader.open("ana", "toon", "42", "c2", UserRole.CURATOR)
        val conversion = checkNotNull(context.conversion)

        fun request(index: Int): Pair<Thread, AtomicReference<Result<ReaderImageContent>>> {
            val result = AtomicReference<Result<ReaderImageContent>>()
            val thread =
                Thread.ofVirtual().start {
                    result.set(runCatching { context.reader.image("ana", opened.readingId, index, UserRole.CURATOR) })
                }
            return thread to result
        }

        val (running, converted) = request(0)
        assertTrue(started.await(10, TimeUnit.SECONDS))
        val (waiting, waited) = request(1)
        until { conversion.waiting == 1 }
        // Someone else's request changes nothing; the reader leaving the waiting image ends its wait.
        context.reader.abandonImage("bia", opened.readingId, 1)
        assertEquals(1, conversion.waiting)
        context.reader.abandonImage("ana", opened.readingId, 1)
        waiting.join(10_000)
        assertEquals("CANCELLED", (waited.get().exceptionOrNull() as SourceFailure).code)
        assertEquals(0, conversion.waiting)
        // Leaving the image being converted stops the engine.
        context.reader.abandonImage("ana", opened.readingId, 0)
        running.join(10_000)
        assertEquals("CANCELLED", (converted.get().exceptionOrNull() as SourceFailure).code)
        assertEquals(0, conversion.running)
        assertEquals(emptyList<String>(), context.leftovers())

        // A request interrupted while it waits for a slot (the client left) stops as well.
        val (blocking, blocked) = request(0)
        until { conversion.running == 1 }
        val (interrupted, failed) = request(1)
        until { conversion.waiting == 1 }
        interrupted.interrupt()
        interrupted.join(10_000)
        assertTrue(failed.get().exceptionOrNull() is InterruptedException, "got ${failed.get()}")
        assertEquals(0, conversion.waiting)
        hold.set(false)
        blocking.join(10_000)
        blocked.get().getOrThrow().use { assertEquals("image/jpeg", it.contentType) }
        assertEquals(emptyList<String>(), context.leftovers())
        // Every runner transfer ended before its conversion: none was cancelled.
        assertTrue(context.runtime.cancelled.isEmpty())
    }

    private fun until(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out" }
            Thread.sleep(1)
        }
    }

    private fun PersistenceFixture.bind(
        libraryId: String,
        sourceId: String?,
        mangaId: String?,
    ) = persistence.db.write {
        val changed =
            ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.libraryId eq libraryId }) {
                it[ServerLibraryEntriesTable.sourceId] = sourceId
                it[ServerLibraryEntriesTable.mangaId] = mangaId
            }
        check(changed == 1)
    }
}
