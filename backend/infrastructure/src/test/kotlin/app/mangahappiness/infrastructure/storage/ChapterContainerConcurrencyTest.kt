package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.ContainerConversionResult
import app.mangahappiness.application.models.StorageCleanup
import app.mangahappiness.application.ports.ChapterOutputRewrite
import app.mangahappiness.application.services.OutputRemovalService
import app.mangahappiness.application.services.StorageService
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.application.stores.OutputRemovalStore
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.infrastructure.storage.RewriteFixture.Companion.eventually
import app.mangahappiness.infrastructure.storage.RewriteFixture.Companion.toJpeg
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * A container conversion racing the paths that delete or replace its chapter: either the deletion
 * or replacement happens while the new output is built and the conversion discards it with
 * `CHAPTER_CHANGED` before moving it, or it arrives during the move and commit, waits for them and
 * then deletes the converted output through the record. A converted output never stays on disk
 * without its downloaded chapter, and the original never stays next to it.
 */
@WithPersistence
class ChapterContainerConcurrencyTest {
    @TempDir lateinit var directory: Path
    private val fixture by lazy { RewriteFixture(directory) }
    private val executor = Executors.newCachedThreadPool()
    private val outputs by lazy { LocalChapterOutputStore(fixture.downloads) }
    private val storage by lazy { StorageService(fixture.database.bean<LibraryCoverStore>(), outputs, fixture.repository, fixture.guard) }
    private val removalStore by lazy { fixture.database.bean<OutputRemovalStore>() }
    private val removals by lazy { OutputRemovalService(removalStore, fixture.repository, outputs, fixture.guard) }

    @AfterEach
    fun stop() {
        executor.shutdownNow()
        executor.awaitTermination(5, TimeUnit.SECONDS)
    }

    /** Starts converting [chapter] to the other container, holding it after its first image until the returned latch opens. */
    private fun heldConversion(chapter: DownloadedChapter): Pair<Future<ContainerConversionResult>, CountDownLatch> {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val conversion =
            executor.submit<ContainerConversionResult> {
                fixture.convert(chapter, progress = { done, _ ->
                    if (done == 1) {
                        entered.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                    }
                })
            }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        return conversion to release
    }

    private fun changed(conversion: Future<ContainerConversionResult>) {
        val failure = assertThrows(ExecutionException::class.java) { conversion.get(5, TimeUnit.SECONDS) }.cause
        assertEquals(ChapterOutputRewrite.CHAPTER_CHANGED, (failure as FileFailure).code)
    }

    /** Neither container of [chapter]'s output is on disk. */
    private fun nothingLeft(chapter: DownloadedChapter) {
        assertFalse(Files.exists(fixture.output(chapter)))
        assertFalse(Files.exists(fixture.downloads.resolve(fixture.counterpart(chapter))))
        assertTrue(fixture.leftovers().isEmpty())
    }

    @Test
    fun `Chapter deleted during its conversion stays deleted and no converted output appears`() {
        val chapter = fixture.download("deleted", cbz = false)
        val (conversion, release) = heldConversion(chapter)
        // The conversion holds no guard while it copies: the deletion goes through at once.
        val cleanup = executor.submit<StorageCleanup> { storage.deleteChapter(chapter.id) }.get(5, TimeUnit.SECONDS)
        assertEquals(1, cleanup.removed)
        release.countDown()
        changed(conversion)
        assertNull(fixture.repository.downloaded(chapter.id))
        nothingLeft(chapter)
    }

    @Test
    fun `replacement by a new download during a conversion discards it and keeps the new download`() {
        for (cbz in listOf(false, true)) {
            val chapter = fixture.download("replaced-$cbz", cbz)
            val (conversion, release) = heldConversion(chapter)
            // A new download of the same chapter completes: its downloaded chapter takes this one's place.
            val newer = DownloadedOutputs(fixture.downloads).write("newer-$cbz", cbz)
            val registration =
                fixture.repository.register(DownloadedOutputs.chapter("newer-$cbz", newer, chapterId = chapter.chapterId, createdAt = 2))
            assertEquals(chapter.id, registration.replaced.single().id)
            // A replaced folder is deleted at once; a CBZ being read stays until its removal runs after the conversion.
            if (!cbz) assertEquals(1, removals.run())
            release.countDown()
            changed(conversion)
            if (cbz) assertEquals(1, removals.run())
            nothingLeft(chapter)
            assertEquals(registration.chapter, fixture.repository.downloaded("newer-$cbz"))
            assertEquals(1, fixture.served(checkNotNull(registration.chapter))?.size)
            assertTrue(removalStore.removals().isEmpty())
        }
    }

    @Test
    fun `a deletion arriving during the move waits for the commit and then deletes the converted output`() {
        for (cbz in listOf(false, true)) {
            for (mode in listOf("manual", "automatic", "bulk")) {
                for (step in listOf(RewriteStep.CHECKED, RewriteStep.CONTAINER_MOVED)) {
                    val chapter = fixture.download("swap-$cbz-$mode-${step.ordinal}", cbz)
                    var deletion: Future<*>? = null
                    val rewriter =
                        fixture.rewriter(reached = { reached ->
                            if (reached == step) {
                                // Manual deletion, or the automatic removal and the bulk deletion with the record
                                // they read before the move.
                                deletion =
                                    executor.submit<Any> {
                                        when (mode) {
                                            "manual" -> storage.deleteChapter(chapter.id)
                                            "automatic" -> storage.deleteDownloaded(chapter)
                                            else -> storage.deleteChapters()
                                        }
                                    }
                                eventually { fixture.guard.waiting(chapter.id) == 1 }
                            }
                        })
                    val result = fixture.convert(chapter, rewriter)
                    assertTrue(result.oldOutputRemoved)
                    val deleted = checkNotNull(deletion).get(5, TimeUnit.SECONDS)
                    assertNotNull(deleted)
                    if (deleted is StorageCleanup) assertEquals(1, deleted.removed, "$cbz $mode $step")
                    if (deleted is Boolean) assertTrue(deleted, "$cbz $mode $step")
                    assertNull(fixture.repository.downloaded(chapter.id), "$cbz $mode $step")
                    nothingLeft(chapter)
                }
            }
        }
    }

    @Test
    fun `a replacement registered while the conversion holds the guard makes it take its output back`() {
        for (cbz in listOf(false, true)) {
            for (step in listOf(RewriteStep.GUARDED, RewriteStep.CONTAINER_MOVED)) {
                val chapter = fixture.download("late-$cbz-${step.ordinal}", cbz)
                val original = fixture.snapshot(chapter)
                val rewriter =
                    fixture.rewriter(reached = { reached ->
                        if (reached == step) {
                            // The chapter is replaced (or its work removed) without the guard: only its record changes.
                            assertTrue(fixture.repository.discard(chapter.id, "REPLACED"))
                        }
                    })
                val failure = assertThrows(FileFailure::class.java) { fixture.convert(chapter, rewriter) }
                assertEquals(ChapterOutputRewrite.CHAPTER_CHANGED, failure.code)
                // The original is untouched until its recorded removal deletes it; the new output never stays.
                assertEquals(original, fixture.snapshot(chapter))
                assertFalse(Files.exists(fixture.downloads.resolve(fixture.counterpart(chapter))))
                assertEquals(1, removals.run())
                nothingLeft(chapter)
                assertTrue(removalStore.removals().isEmpty())
            }
        }
    }

    @Test
    fun `a recorded removal arriving after the commit deletes the converted output`() {
        val chapter = fixture.download("removed", cbz = false)
        var removal: Future<Int>? = null
        val rewriter =
            fixture.rewriter(reached = { step ->
                if (step == RewriteStep.COMMITTED) {
                    // The chapter is replaced right after the commit: its record names the converted output.
                    assertTrue(fixture.repository.discard(chapter.id, "REPLACED"))
                    removal = executor.submit<Int> { removals.run() }
                    eventually { fixture.guard.waiting(chapter.id) == 1 }
                }
            })
        assertTrue(fixture.convert(chapter, rewriter).oldOutputRemoved)
        assertEquals(1, checkNotNull(removal).get(5, TimeUnit.SECONDS))
        nothingLeft(chapter)
        assertTrue(removalStore.removals().isEmpty())
    }

    @Test
    fun `a container conversion and another rewrite of the same chapter never run together`() {
        val chapter = fixture.download("twice", cbz = false)
        val (conversion, release) = heldConversion(chapter)
        for (attempt in listOf<() -> Any>(
            { fixture.convert(chapter) },
            { fixture.rewriter().rewrite(chapter, toJpeg()) { false } },
        )) {
            val failure = assertThrows(FileFailure::class.java) { attempt() }
            assertEquals(ChapterOutputRewrite.REWRITE_IN_PROGRESS, failure.code)
        }
        assertEquals(listOf("rewrite-${chapter.id}"), fixture.leftovers())
        release.countDown()
        val moved = conversion.get(5, TimeUnit.SECONDS)
        assertTrue(fixture.leftovers().isEmpty())

        // And the other way round: an image conversion running refuses a container conversion.
        val converted = checkNotNull(fixture.repository.downloaded(chapter.id))
        assertEquals(moved.relativePath, converted.relativePath)
        val entered = CountDownLatch(1)
        val done = CountDownLatch(1)
        val rewrite =
            executor.submit<Boolean> {
                fixture
                    .rewriter()
                    .rewrite(
                        converted,
                        toJpeg {
                            if (it.index == 0) {
                                entered.countDown()
                                check(done.await(5, TimeUnit.SECONDS))
                            }
                        },
                    ) { false }
                    .changed
            }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val failure = assertThrows(FileFailure::class.java) { fixture.convert(converted) }
        assertEquals(ChapterOutputRewrite.REWRITE_IN_PROGRESS, failure.code)
        done.countDown()
        assertTrue(rewrite.get(5, TimeUnit.SECONDS))
        assertEquals(converted, fixture.repository.downloaded(chapter.id))
        assertEquals(3, fixture.served(converted)?.size)
        assertTrue(fixture.leftovers().isEmpty())
    }
}
