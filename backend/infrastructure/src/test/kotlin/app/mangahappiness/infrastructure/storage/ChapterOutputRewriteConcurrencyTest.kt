package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.OutputRewriteResult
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
 * A rewrite (an image conversion) racing the paths that delete or replace its chapter: either the
 * deletion or replacement happens while images are transformed and the rewrite discards its result
 * with `CHAPTER_CHANGED`, or it arrives during the swap, waits for it and then deletes the new
 * output. A converted output never stays on disk without its downloaded chapter.
 */
@WithPersistence
class ChapterOutputRewriteConcurrencyTest {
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

    /** Starts rewriting [chapter] to JPEG, holding the first image until the returned latch opens. */
    private fun heldRewrite(chapter: DownloadedChapter): Pair<Future<OutputRewriteResult>, CountDownLatch> {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val rewrite =
            executor.submit<OutputRewriteResult> {
                fixture.rewriter().rewrite(
                    chapter,
                    toJpeg {
                        if (it.index == 0) {
                            entered.countDown()
                            check(release.await(5, TimeUnit.SECONDS))
                        }
                    },
                ) { false }
            }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        return rewrite to release
    }

    private fun changed(rewrite: Future<OutputRewriteResult>) {
        val failure = assertThrows(ExecutionException::class.java) { rewrite.get(5, TimeUnit.SECONDS) }.cause
        assertEquals(ChapterOutputRewrite.CHAPTER_CHANGED, (failure as FileFailure).code)
    }

    @Test
    fun `Chapter deleted during its conversion stays deleted and no converted output appears`() {
        val chapter = fixture.download("deleted", cbz = false)
        val (rewrite, release) = heldRewrite(chapter)
        // The rewrite holds no guard while it transforms: the deletion goes through at once.
        val cleanup = executor.submit<StorageCleanup> { storage.deleteChapter(chapter.id) }.get(5, TimeUnit.SECONDS)
        assertEquals(1, cleanup.removed)
        release.countDown()
        changed(rewrite)
        assertNull(fixture.repository.downloaded(chapter.id))
        assertFalse(Files.exists(fixture.output(chapter)))
        assertTrue(fixture.leftovers().isEmpty())
    }

    @Test
    fun `a deletion arriving during the swap waits for it and then deletes the converted output`() {
        for (cbz in listOf(false, true)) {
            for (automatic in listOf(false, true)) {
                val chapter = fixture.download("swap-$cbz-$automatic", cbz)
                var deletion: Future<*>? = null
                val rewriter =
                    fixture.rewriter(reached = { step ->
                        if (step == RewriteStep.CHECKED) {
                            // Manual deletion, or the automatic removal (StorageService.deleteDownloaded).
                            deletion =
                                executor.submit<Any> {
                                    if (automatic) storage.deleteDownloaded(chapter) else storage.deleteChapter(chapter.id)
                                }
                            eventually { fixture.guard.waiting(chapter.id) == 1 }
                        }
                    })
                val result = rewriter.rewrite(chapter, toJpeg()) { false }
                assertTrue(result.changed)
                assertNotNull(checkNotNull(deletion).get(5, TimeUnit.SECONDS))
                assertNull(fixture.repository.downloaded(chapter.id))
                assertFalse(Files.exists(fixture.output(chapter)), "converted output deleted ($cbz, $automatic)")
                assertTrue(fixture.leftovers().isEmpty())
            }
        }
    }

    @Test
    fun `a recorded removal arriving during the swap waits for it and then deletes the converted output`() {
        val chapter = fixture.download("removed", cbz = false)
        var removal: Future<Int>? = null
        val rewriter =
            fixture.rewriter(reached = { step ->
                if (step == RewriteStep.CHECKED) {
                    // The chapter is replaced or its work removed right after the rewrite checked it.
                    assertTrue(fixture.repository.discard(chapter.id, "REPLACED"))
                    removal = executor.submit<Int> { removals.run() }
                    eventually { fixture.guard.waiting(chapter.id) == 1 }
                }
            })
        assertTrue(rewriter.rewrite(chapter, toJpeg()) { false }.changed)
        assertEquals(1, checkNotNull(removal).get(5, TimeUnit.SECONDS))
        assertFalse(Files.exists(fixture.output(chapter)))
        assertTrue(removalStore.removals().isEmpty())
        assertTrue(fixture.leftovers().isEmpty())
    }

    @Test
    fun `replacement by a new download during a rewrite discards the rewrite and keeps the new download`() {
        for (cbz in listOf(false, true)) {
            val chapter = fixture.download("replaced-$cbz", cbz)
            val original = fixture.snapshot(chapter)
            val (rewrite, release) = heldRewrite(chapter)
            // A new download of the same chapter completes: its downloaded chapter takes this one's place.
            val newer = DownloadedOutputs(fixture.downloads).write("newer-$cbz", cbz)
            val registration =
                fixture.repository.register(DownloadedOutputs.chapter("newer-$cbz", newer, chapterId = chapter.chapterId, createdAt = 2))
            assertEquals(chapter.id, registration.replaced.single().id)
            val newerBytes = Files.readAllBytes(fixture.downloads.resolve(newer).let { if (cbz) it else it.resolve("manifest.json") })
            if (!cbz) {
                // The replaced output is deleted at once: no rewrite holds the guard while it transforms.
                assertEquals(1, removals.run())
            }
            release.countDown()
            changed(rewrite)
            if (cbz) {
                // The rewrite never swapped: the replaced archive is still the original until its removal runs.
                assertEquals(original, fixture.snapshot(chapter))
                assertEquals(1, removals.run())
            }
            assertFalse(Files.exists(fixture.output(chapter)))
            assertEquals(registration.chapter, fixture.repository.downloaded("newer-$cbz"))
            assertTrue(
                newerBytes.contentEquals(
                    Files.readAllBytes(fixture.downloads.resolve(newer).let { if (cbz) it else it.resolve("manifest.json") }),
                ),
            )
            assertTrue(removalStore.removals().isEmpty())
            assertTrue(fixture.leftovers().isEmpty())
        }
    }

    @Test
    fun `a second rewrite of the same chapter is refused while the first runs and never touches its work folder`() {
        val chapter = fixture.download("twice", cbz = false)
        val (rewrite, release) = heldRewrite(chapter)
        // Another rewriter instance cannot share, settle or delete the running rewrite's folder.
        for (attempt in listOf<() -> Any>({ fixture.rewriter().rewrite(chapter, toJpeg()) { false } })) {
            val failure = assertThrows(FileFailure::class.java) { attempt() }
            assertEquals(ChapterOutputRewrite.REWRITE_IN_PROGRESS, failure.code)
        }
        assertEquals(listOf("rewrite-${chapter.id}"), fixture.leftovers())
        release.countDown()
        assertTrue(rewrite.get(5, TimeUnit.SECONDS).changed)
        assertEquals(3, fixture.served(chapter)?.size)
        assertTrue(fixture.leftovers().isEmpty())
        // Once it finished, the chapter can be rewritten again.
        assertFalse(fixture.rewriter().rewrite(chapter, toJpeg()) { false }.changed)
    }

    @Test
    fun `a replacement registered while the rewrite holds the guard makes it discard its result`() {
        val chapter = fixture.download("late-replaced", cbz = true)
        val original = fixture.snapshot(chapter)
        val rewriter =
            fixture.rewriter(reached = { step ->
                if (step == RewriteStep.GUARDED) {
                    val newer = DownloadedOutputs(fixture.downloads).write("late-newer", cbz = true)
                    fixture.repository.register(
                        DownloadedOutputs.chapter("late-newer", newer, chapterId = chapter.chapterId, createdAt = 2),
                    )
                }
            })
        val failure = assertThrows(FileFailure::class.java) { rewriter.rewrite(chapter, toJpeg()) { false } }
        assertEquals(ChapterOutputRewrite.CHAPTER_CHANGED, failure.code)
        assertEquals(original, fixture.snapshot(chapter))
        assertEquals(1, removals.run())
        assertFalse(Files.exists(fixture.output(chapter)))
        assertTrue(fixture.leftovers().isEmpty())
    }
}
