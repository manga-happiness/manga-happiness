package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.ChapterImportFailure
import app.mangahappiness.application.models.ImportLimits
import app.mangahappiness.application.services.ChapterImportService
import app.mangahappiness.application.services.ChapterImportService.QueueAction
import app.mangahappiness.application.stores.ChapterImportStore
import app.mangahappiness.domain.models.imports.ChapterImportItem
import app.mangahappiness.domain.models.imports.ChapterImportSession
import app.mangahappiness.domain.models.imports.ImportOutcome
import app.mangahappiness.domain.models.imports.ImportSessionState
import app.mangahappiness.infrastructure.storage.ChapterImportFixture.Companion.png
import app.mangahappiness.infrastructure.storage.ChapterImportFixture.Companion.tree
import app.mangahappiness.infrastructure.storage.ChapterImportFixture.Companion.zip
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.nio.file.Path

/** The server queue of chapter imports: order, pause, cancellation, moves, history, shared space and warnings. */
@WithPersistence
class ChapterImportQueueTest {
    @TempDir lateinit var directory: Path
    private val fixture by lazy { ChapterImportFixture(directory, ImportArchiveLimits(maxEntries = 8)) }

    private val work by lazy { fixture.work("Solo Leveling", "manga", (60 downTo 1).map { fixture.chapter("c$it", "$it") }) }

    /** The order in which the queue took each import to apply it, read from the store's writes. */
    private val started = mutableListOf<String>()

    /** Called once after the result of the first item of an import is stored, while the queue is applying it. */
    private var afterFirstItem: ((ChapterImportService, String) -> Unit)? = null

    private lateinit var service: ChapterImportService

    /** The store with a recorder of the queue's takes and a hook in the middle of an import. */
    private fun recording(): ChapterImportStore =
        object : ChapterImportStore by fixture.store {
            override fun update(session: ChapterImportSession): Boolean =
                fixture.store.update(session).also {
                    if (it && session.state == ImportSessionState.APPLYING) started += session.id
                }

            override fun updateItems(items: List<ChapterImportItem>) {
                fixture.store.updateItems(items)
                val hook = afterFirstItem ?: return
                val item = items.singleOrNull() ?: return
                if (item.result?.outcome == ImportOutcome.IMPORTED) {
                    afterFirstItem = null
                    hook(service, item.sessionId)
                }
            }
        }

    private fun queueService(worker: java.util.concurrent.ExecutorService = InlineExecutor()) =
        fixture.service(worker = worker, store = recording()).also { service = it }

    /** A reviewed draft of [owner] with one archive per chapter number, every item assigned to the work. */
    private fun lot(
        owner: String,
        vararg numbers: Int,
    ): String {
        val session = service.start(owner).session.id
        for (number in numbers) {
            val bytes = zip(listOf("1.png" to png(20, 20 + number, number)))
            service.upload(owner, session, "Cap. $number.cbz", bytes.size.toLong(), ByteArrayInputStream(bytes))
        }
        service.analyze(owner, session)
        val view = service.session(owner, session)
        service.assign(owner, session, view.items.map { it.id }, work.libraryId)
        return session
    }

    private fun state(id: String) = checkNotNull(fixture.store.session(id)).state

    private fun outcomes(id: String) = fixture.store.items(id).map { it.result?.outcome }

    @Test
    fun `confirmed imports wait in one queue and are applied one at a time in order`() {
        work
        val worker = ManualExecutor()
        queueService(worker)
        val owner = fixture.user("curator")
        val other = fixture.user("other")
        val first = lot(owner, 1)
        service.confirm(owner, first, replace = false)
        val second = lot(other, 2)
        service.confirm(other, second, replace = false)
        // A draft is analyzed and reviewed while two imports wait: the analysis never waits for the queue.
        val third = lot(owner, 3)
        assertEquals(ImportSessionState.REVIEW, state(third))
        service.confirm(owner, third, replace = false)

        val queue = service.queue()
        assertEquals(listOf(first, second, third), queue.map { it.session.id })
        assertEquals(listOf("curator", "other", "curator"), queue.map { it.ownerName })
        assertEquals(listOf("Solo Leveling"), queue.first().titles)
        assertTrue(queue.all { it.session.state == ImportSessionState.QUEUED })

        worker.runAll()
        assertEquals(listOf(first, second, third), started)
        assertTrue(listOf(first, second, third).all { state(it) == ImportSessionState.DONE })
        assertTrue(service.queue().isEmpty())
        assertEquals(3, service.history(1, 20).total)
    }

    @Test
    fun `pausing the running import ends its current chapter and the next one starts`() {
        work
        val worker = ManualExecutor()
        queueService(worker)
        val owner = fixture.user("curator")
        val running = lot(owner, 10, 11, 12).also { service.confirm(owner, it, replace = false) }
        val next = lot(owner, 13).also { service.confirm(owner, it, replace = false) }
        afterFirstItem = { service, id -> service.pause(id) }
        worker.runAll()

        assertEquals(listOf(running, next), started)
        assertEquals(ImportSessionState.PAUSED, state(running))
        assertEquals(listOf(ImportOutcome.IMPORTED, null, null), outcomes(running))
        assertEquals(ImportSessionState.DONE, state(next))
        // Paused, it keeps its files and its place; resumed, it imports the rest.
        assertTrue(
            fixture.downloads
                .resolve("staging/imports/$running")
                .tree()
                .isNotEmpty(),
        )
        assertEquals(listOf(running), service.queue().map { it.session.id })
        service.resume(running)
        worker.runAll()
        assertEquals(ImportSessionState.DONE, state(running))
        assertEquals(List(3) { ImportOutcome.IMPORTED }, outcomes(running))
    }

    @Test
    fun `a paused import keeps its place and returns to it, and pause all leaves later imports running`() {
        work
        val worker = ManualExecutor()
        queueService(worker)
        val owner = fixture.user("curator")
        val (a, b, c, d) = listOf(1, 2, 3, 4).map { lot(owner, it).also { id -> service.confirm(owner, id, replace = false) } }
        service.pause(b)
        assertEquals(listOf(a, b, c, d), service.queue().map { it.session.id })
        service.resume(b)
        worker.runAll()
        assertEquals(listOf(a, b, c, d), started)

        started.clear()
        val (e, f) = listOf(5, 6).map { lot(owner, it).also { id -> service.confirm(owner, id, replace = false) } }
        assertEquals(2, service.changeAll(QueueAction.PAUSE))
        val g = lot(owner, 7)
        service.confirm(owner, g, replace = false)
        worker.runAll()
        assertEquals(listOf(g), started)
        assertEquals(listOf(e, f), service.queue().map { it.session.id })
        assertEquals(2, service.changeAll(QueueAction.RESUME))
        worker.runAll()
        assertEquals(listOf(g, e, f), started)
        assertEquals(
            ChapterImportFailure.INVALID_STATE,
            assertThrows<ChapterImportFailure> { service.pause(e) }.code,
        )
    }

    @Test
    fun `an import taken behind paused ones moves first, and a pause leaves it there`() {
        work
        val worker = ManualExecutor()
        queueService(worker)
        val owner = fixture.user("curator")
        val (a, b) = listOf(1, 2).map { lot(owner, it).also { id -> service.confirm(owner, id, replace = false) } }
        service.changeAll(QueueAction.PAUSE)
        val c = lot(owner, 3, 4).also { service.confirm(owner, it, replace = false) }
        afterFirstItem = { service, id -> service.pause(id) }
        worker.runAll()

        assertEquals(listOf(c), started)
        assertEquals(listOf(c, a, b), service.queue().map { it.session.id })
        assertEquals(ImportSessionState.PAUSED, state(c))
    }

    @Test
    fun `cancelling the running import keeps what it imported and reports the rest as cancelled`() {
        work
        queueService()
        val owner = fixture.user("curator")
        val lot = lot(owner, 20, 21, 22)
        afterFirstItem = { service, id -> service.cancel(id) }
        service.confirm(owner, lot, replace = false)

        assertEquals(ImportSessionState.CANCELLED, state(lot))
        assertEquals(listOf(ImportOutcome.IMPORTED, ImportOutcome.CANCELLED, ImportOutcome.CANCELLED), outcomes(lot))
        val imported =
            checkNotNull(
                fixture.store
                    .items(lot)
                    .first()
                    .result
                    ?.jobId,
            )
        assertNotNull(fixture.reader.images(checkNotNull(fixture.repository.downloaded(imported))))
        assertTrue(
            fixture.downloads
                .resolve("staging/imports/$lot")
                .tree()
                .isEmpty(),
        )
        val history = service.history(1, 20).batches.single()
        assertEquals(mapOf(ImportOutcome.IMPORTED to 1, ImportOutcome.CANCELLED to 2), history.counts.outcomes)
        assertEquals(mapOf(ImportOutcome.CANCELLED to mapOf("CANCELLED" to 2)), history.counts.reasons)
        assertNotNull(history.session.finishedAt)
    }

    @Test
    fun `the history says why items failed, as for an image cut before its end`() {
        work
        queueService()
        val owner = fixture.user("curator")
        val session = service.start(owner).session.id
        // A PNG without its final IEND chunk: the analysis reads its header, the promotion refuses it.
        val whole = png(20, 30, 3)
        val cut = whole.copyOf(whole.size - 12)
        for ((name, image) in listOf("Cap. 7.cbz" to whole, "Cap. 8.cbz" to cut, "Cap. 9.cbz" to cut)) {
            val bytes = zip(listOf("1.png" to image))
            service.upload(owner, session, name, bytes.size.toLong(), ByteArrayInputStream(bytes))
        }
        service.analyze(owner, session)
        val view = service.session(owner, session)
        assertTrue(view.items.all { it.valid })
        service.assign(owner, session, view.items.map { it.id }, work.libraryId)
        service.confirm(owner, session, replace = false)

        val batch = service.history(1, 20).batches.single()
        assertEquals(mapOf(ImportOutcome.IMPORTED to 1, ImportOutcome.FAILED to 2), batch.counts.outcomes)
        assertEquals(mapOf(ImportOutcome.FAILED to mapOf("INVALID_IMAGE_BYTES" to 2)), batch.counts.reasons)
    }

    @Test
    fun `a finished import keeps only the files that failed, and a retry imports them again`() {
        work
        queueService()
        val owner = fixture.user("curator")
        val session = service.start(owner).session.id
        val whole = png(20, 30, 3)
        val cut = whole.copyOf(whole.size - 12)
        for ((name, image) in listOf("Cap. 7.cbz" to whole, "Cap. 8.cbz" to cut, "Obra/Cap 9/1.png" to cut)) {
            val bytes = if (name.endsWith(".cbz")) zip(listOf("1.png" to image)) else image
            service.upload(owner, session, name, bytes.size.toLong(), ByteArrayInputStream(bytes))
        }
        service.analyze(owner, session)
        val items = service.session(owner, session).items
        service.assign(owner, session, items.map { it.id }, work.libraryId)
        service.confirm(owner, session, replace = false)

        // Only the two items that failed keep their files, counted as pending space.
        val uploads = fixture.downloads.resolve("staging/imports/$session")
        assertEquals(listOf("upload/Cap. 8.cbz", "upload/Obra/Cap 9/1.png"), uploads.tree().sorted())
        val finished = service.history(1, 20).batches.single()
        assertTrue(finished.retryable)
        assertTrue(service.session(owner, session).retryable)
        assertEquals(items.filter { it.path != "Cap. 7.cbz" }.sumOf { it.bytes }, service.drafts(owner).space.total)
        assertEquals(ChapterImportFailure.INVALID_STATE, assertThrows<ChapterImportFailure> { service.pause(session) }.code)

        // The source of the failure is gone (here, the files are whole again): the retry imports them.
        java.nio.file.Files
            .write(fixture.imports.uploadPath(session, "Cap. 8.cbz"), zip(listOf("1.png" to whole)))
        java.nio.file.Files
            .write(fixture.imports.uploadPath(session, "Obra/Cap 9/1.png"), whole)
        service.retry(session)
        assertEquals(ImportSessionState.DONE, state(session))
        assertEquals(List(3) { ImportOutcome.IMPORTED }, outcomes(session))
        assertTrue(uploads.tree().isEmpty())
        val retried = service.history(1, 20).batches.single()
        assertFalse(retried.retryable)
        assertEquals(0L, service.drafts(owner).space.total)
        assertEquals(ChapterImportFailure.INVALID_STATE, assertThrows<ChapterImportFailure> { service.retry(session) }.code)
    }

    @Test
    fun `removing a failed import from the history deletes the files it kept, and a cancelled one keeps none`() {
        work
        queueService()
        val owner = fixture.user("curator")
        val whole = png(20, 30, 3)
        val failing = service.start(owner).session.id
        val bytes = zip(listOf("1.png" to whole.copyOf(whole.size - 12)))
        service.upload(owner, failing, "Cap. 11.cbz", bytes.size.toLong(), ByteArrayInputStream(bytes))
        service.analyze(owner, failing)
        service.assign(owner, failing, service.session(owner, failing).items.map { it.id }, work.libraryId)
        service.confirm(owner, failing, replace = false)
        val uploads = fixture.downloads.resolve("staging/imports/$failing")
        assertTrue(uploads.tree().isNotEmpty())
        // The expiry sweep keeps the files of a retryable import.
        fixture.clock += fixture.limits.expiryMillis * 2
        service.expire()
        assertTrue(uploads.tree().isNotEmpty())
        service.removeFromHistory(failing)
        assertTrue(uploads.tree().isEmpty())

        val worker = ManualExecutor()
        queueService(worker)
        val cancelled = lot(owner, 12)
        service.confirm(owner, cancelled, replace = false)
        service.cancel(cancelled)
        assertFalse(
            service
                .history(1, 20)
                .batches
                .single()
                .retryable,
        )
        assertEquals(ChapterImportFailure.INVALID_STATE, assertThrows<ChapterImportFailure> { service.retry(cancelled) }.code)
    }

    @Test
    fun `cancel all cancels the queue, never the drafts`() {
        work
        val worker = ManualExecutor()
        queueService(worker)
        val owner = fixture.user("curator")
        val waiting = lot(owner, 30, 31).also { service.confirm(owner, it, replace = false) }
        val paused = lot(owner, 32).also { service.confirm(owner, it, replace = false) }
        service.pause(paused)
        val draft = lot(owner, 33)

        assertEquals(2, service.changeAll(QueueAction.CANCEL))
        worker.runAll()
        assertEquals(ImportSessionState.CANCELLED, state(waiting))
        assertEquals(ImportSessionState.CANCELLED, state(paused))
        assertEquals(List(2) { ImportOutcome.CANCELLED }, outcomes(waiting))
        assertTrue(fixture.repository.all().isEmpty())
        assertTrue(
            fixture.downloads
                .resolve("staging/imports/$waiting")
                .tree()
                .isEmpty(),
        )
        assertEquals(ImportSessionState.REVIEW, state(draft))
        assertTrue(started.isEmpty())
    }

    @Test
    fun `imports move in the queue while the running one stays first`() {
        work
        val worker = ManualExecutor()
        queueService(worker)
        val owner = fixture.user("curator")
        val (a, b, c, d) = listOf(1, 2, 3, 4).map { lot(owner, it).also { id -> service.confirm(owner, id, replace = false) } }
        service.move(d, b)
        assertEquals(listOf(a, b, d, c), service.queue().map { it.session.id })
        service.move(c, null)
        assertEquals(listOf(c, a, b, d), service.queue().map { it.session.id })

        // While A runs, moving E to the start puts it right after A; A itself cannot move.
        val e = lot(owner, 5).also { service.confirm(owner, it, replace = false) }
        service.move(a, null)
        afterFirstItem = { service, id ->
            assertEquals(
                ChapterImportFailure.INVALID_STATE,
                assertThrows<ChapterImportFailure> { service.move(id, null) }.code,
            )
            service.move(e, null)
            assertEquals(listOf(a, e, c, b, d), service.queue().map { it.session.id })
            assertTrue(service.queue().first().running)
        }
        worker.runAll()
        assertEquals(listOf(a, e, c, b, d), started)

        // Moving an import that left the queue, or after one that did, is a typed conflict.
        val f = lot(owner, 6).also { service.confirm(owner, it, replace = false) }
        assertEquals(ChapterImportFailure.QUEUE_CHANGED, assertThrows<ChapterImportFailure> { service.move(a, null) }.code)
        assertEquals(ChapterImportFailure.QUEUE_CHANGED, assertThrows<ChapterImportFailure> { service.move(f, a) }.code)
    }

    @Test
    fun `finished imports stay in the history until removed, and removing never touches downloads`() {
        work
        queueService()
        val owner = fixture.user("curator")
        val lots = (40..44).map { lot(owner, it).also { id -> service.confirm(owner, id, replace = false) } }
        val waiting = ManualExecutor()
        queueService(waiting)
        val unfinished = lot(owner, 45).also { service.confirm(owner, it, replace = false) }

        val firstPage = service.history(1, 2)
        assertEquals(5, firstPage.total)
        assertEquals(2, firstPage.batches.size)
        assertEquals(ChapterImportFailure.INVALID_PAGE, assertThrows<ChapterImportFailure> { service.history(0, 20) }.code)

        service.removeFromHistory(lots.first())
        assertNull(fixture.store.session(lots.first()))
        assertEquals(5, fixture.repository.all().size)
        assertEquals(ChapterImportFailure.INVALID_STATE, assertThrows<ChapterImportFailure> { service.removeFromHistory(unfinished) }.code)

        assertEquals(4, service.clearHistory())
        assertEquals(0, service.history(1, 20).total)
        assertEquals(5, fixture.repository.all().size)
        assertEquals(listOf(unfinished), service.queue().map { it.session.id })
    }

    @Test
    fun `the review warns about a chapter another queued import brings, and the queue order decides`() {
        work
        val worker = ManualExecutor()
        queueService(worker)
        val owner = fixture.user("curator")
        val other = fixture.user("other")
        val first = lot(other, 50).also { service.confirm(other, it, replace = false) }
        // A draft of someone else with the same chapter is never compared.
        lot(fixture.user("third"), 50)
        val second = lot(owner, 50, 51)

        val review = service.session(owner, second)
        val repeated = review.items.single { it.path == "Cap. 50.cbz" }
        assertEquals(listOf(first), review.elsewhere[repeated.id]?.map { it.sessionId })
        assertEquals(
            "other",
            review.elsewhere
                .getValue(repeated.id)
                .single()
                .ownerName,
        )
        assertEquals(
            1,
            review.elsewhere
                .getValue(repeated.id)
                .single()
                .position,
        )
        assertEquals(1, review.elsewhere.size)
        assertTrue(review.blockers.isEmpty())

        service.confirm(owner, second, replace = false)
        worker.runAll()
        val results = fixture.store.items(second).associate { it.path to it.result }
        assertEquals(ImportOutcome.SKIPPED, results.getValue("Cap. 50.cbz")?.outcome)
        assertEquals("ALREADY_DOWNLOADED", results.getValue("Cap. 50.cbz")?.reason)
        assertEquals(ImportOutcome.IMPORTED, results.getValue("Cap. 51.cbz")?.outcome)
    }

    @Test
    fun `a restart puts the import an earlier process was applying back in the queue`() {
        work
        val worker = ManualExecutor()
        queueService(worker)
        val owner = fixture.user("curator")
        val lot = lot(owner, 55).also { service.confirm(owner, it, replace = false) }
        val queued = checkNotNull(fixture.store.session(lot))
        assertTrue(fixture.store.update(queued.copy(state = ImportSessionState.APPLYING, attempt = 3)))

        queueService().recover()
        assertEquals(ImportSessionState.DONE, state(lot))
        assertEquals(4, checkNotNull(fixture.store.session(lot)).attempt)
        assertEquals(listOf(ImportOutcome.IMPORTED), outcomes(lot))
    }

    @Test
    fun `a stopped queue applies nothing until the next start, as before a restore`() {
        work
        queueService()
        val owner = fixture.user("curator")
        val lot = lot(owner, 56)
        service.close()
        service.confirm(owner, lot, replace = false)
        assertEquals(ImportSessionState.QUEUED, state(lot))
        assertTrue(started.isEmpty())

        queueService().recover()
        assertEquals(ImportSessionState.DONE, state(lot))
    }

    @Test
    fun `every pending import shares one space limit, drafts included`() {
        val limited =
            ChapterImportFixture(
                java.nio.file.Files
                    .createDirectories(directory.resolve("limited")),
                limits = ImportLimits(maxPendingBytes = 3_000),
            )
        limited.work("Solo Leveling", "manga", listOf(limited.chapter("c1", "1")))
        val service = limited.service(worker = ManualExecutor())
        val owner = limited.user("curator")
        val other = limited.user("other")
        val bytes = ByteArray(1_000) { it.toByte() }

        fun upload(
            user: String,
            session: String,
            name: String,
            content: ByteArray = bytes,
            declared: Long? = content.size.toLong(),
        ) = service.upload(user, session, "Folder/$name", declared, ByteArrayInputStream(content))

        val mine = service.start(owner).session.id
        upload(owner, mine, "1.png")
        val theirs = service.start(other).session.id
        upload(other, theirs, "1.png")
        upload(other, theirs, "2.png")
        assertEquals(3_000L, service.drafts(owner).space.total)
        assertEquals(1_000L, service.drafts(owner).space.ownDrafts)

        val refused = assertThrows<ChapterImportFailure> { upload(owner, mine, "2.png") }
        assertEquals(ChapterImportFailure.PENDING_SPACE_FULL, refused.code)
        assertEquals(3_000L, refused.limit)
        assertEquals(1_000L, refused.draftBytes)
        assertEquals(2_000L, refused.otherBytes)
        // Without a declared length nothing is left to stream into either.
        assertEquals(
            ChapterImportFailure.PENDING_SPACE_FULL,
            assertThrows<ChapterImportFailure> { upload(owner, mine, "3.png", declared = null) }.code,
        )
        assertFalse(
            limited.downloads
                .resolve("staging/imports/$mine/upload/Folder/2.png")
                .toFile()
                .exists(),
        )

        // Discarding a draft frees its space.
        service.discard(other, theirs)
        upload(owner, mine, "2.png")
        assertEquals(2_000L, service.drafts(owner).space.total)
    }
}
