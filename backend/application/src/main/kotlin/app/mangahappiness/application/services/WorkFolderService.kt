package app.mangahappiness.application.services

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.ChapterMove
import app.mangahappiness.application.ports.ChapterOutputRewrite
import app.mangahappiness.application.ports.DownloadedChapterGuard
import app.mangahappiness.application.ports.WorkFolderFiles
import app.mangahappiness.application.ports.WorkFolderPlaces
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.WorkFolderStore
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.WorkFolder
import app.mangahappiness.domain.models.download.WorkFolderOwner
import app.mangahappiness.domain.services.OutputLayoutBusinessService
import java.io.IOException
import java.io.UncheckedIOException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The one folder of each work, whose name never changes once chosen, and the single trip of the
 * chapters that are outside it.
 *
 * Nothing here looks for chapters out of place. The ones that need a place wait in a durable list:
 * every downloaded chapter once, when the server updates from the layout that split the works, and
 * later only those an action leaves in another folder. Each one is moved at most once and leaves the
 * list; an interrupted pass goes on from what is left at the next start, and with the list empty
 * nothing runs until an action adds to it.
 *
 * Invariants:
 * - A chapter moves holding its guard, by one rename followed by one conditional update. An
 *   interruption in between is settled by the next look at that chapter ([settle] or the next pass).
 * - Nothing is copied, overwritten or deleted, except old folders left empty.
 * - A chapter that joins the folder takes its series, so other programs show one work.
 */
class WorkFolderService(
    private val store: WorkFolderStore,
    private val downloads: DownloadedChapterStore,
    private val files: WorkFolderFiles,
    private val guard: DownloadedChapterGuard,
    private val rewriter: ChapterOutputRewrite,
    private val log: WorkLog = WorkLog.NONE,
    private val retryMillis: Long = 60_000,
) : WorkFolderPlaces,
    AutoCloseable {
    @Volatile
    private var stopped = false

    /** Runs the passes, one at a time; its thread ends when there is nothing to do. */
    private val worker =
        ScheduledThreadPoolExecutor(1) { Thread(it, "manga-work-folders").apply { isDaemon = true } }.apply {
            setKeepAliveTime(1, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
            executeExistingDelayedTasksAfterShutdownPolicy = false
        }
    private val reported = HashSet<String>()

    /** What became of one waiting chapter. */
    private enum class Step {
        /** It is in the folder of its work: it leaves the list. */
        SETTLED,

        /** It has no files, or was deleted meanwhile: there is nothing to move. */
        GONE,

        /** Something of the moment prevented it: it is tried again after a while. */
        RETRY,

        /** Something that is not its output takes its place: it waits for the next start. */
        BLOCKED,
    }

    /** The folder where an output of [work] (of the library work [libraryId], when it has one) is saved, named from [title] when the work has none yet. */
    override fun place(
        libraryId: String?,
        work: MangaIdentity,
        title: String,
    ): WorkFolder = ensure(store.owner(libraryId, work), title) ?: checkNotNull(ensure(WorkFolderOwner.Source(work), title))

    /** The folder name of the library work [libraryId], for an output saved before the work exists here (a restore). */
    fun nameFor(
        libraryId: String,
        title: String,
    ): String {
        val owner = WorkFolderOwner.Library(libraryId)
        return store.folder(owner)?.name
            ?: files.endingWith(OutputLayoutBusinessService.suffix(owner)).firstOrNull()
            ?: OutputLayoutBusinessService.folder(title, owner).name
    }

    /** The recorded folder name of a work, or null when it has none. */
    fun recorded(
        libraryId: String?,
        work: MangaIdentity,
    ): String? = store.folder(store.owner(libraryId, work))?.name

    /** Puts the chapters already waiting in place, in the background, and from now on those an action leaves waiting. */
    fun start() {
        store.onWaiting { schedule(0) }
        schedule(0)
    }

    /** Ends the pass in progress at the next chapter; the process or its database is about to stop. */
    fun stop() {
        stopped = true
        worker.shutdown()
        runCatching { worker.awaitTermination(STOP_SECONDS, TimeUnit.SECONDS) }
    }

    override fun close() = stop()

    /**
     * Fixes the record of [chapter] when its output was moved and the stop or the reading came before
     * the record followed. Returns the chapter as it is recorded now when that is another place.
     */
    fun settle(chapter: DownloadedChapter): DownloadedChapter? {
        val current = guard.locked(chapter.id) { downloads.downloaded(chapter.id) } ?: return null
        if (current.relativePath != chapter.relativePath) return current
        val folder = store.folder(ownerOf(current)) ?: return null
        if (inPlace(current, folder)) return null
        return try {
            guard.locked(current.id) { if (move(current.id, folder) == ChapterMove.MOVED) downloads.downloaded(current.id) else null }
        } catch (_: IOException) {
            null
        }
    }

    /** One pass over the waiting chapters. Returns whether some should be tried again after a while. */
    @Synchronized
    fun unite(): Boolean {
        val waiting = store.waiting()
        if (waiting.isEmpty()) return false
        val known = store.folders().associateBy { it.owner }
        val (settled, left) =
            waiting.partition { chapter ->
                known[ownerOf(chapter)]?.let { inPlace(chapter, it) && chapter.mangaTitle == it.series } == true
            }
        store.settled(settled.map { it.id })
        if (left.isEmpty()) return false
        // Without any folder the volume may be missing: nothing is decided about chapters nobody can see.
        if (!files.present()) {
            report("library", "has no folders; the chapters wait")
            return true
        }
        log.info("Download folders: putting ${left.size} chapters in the folder of their work")
        var done = 0
        var retry = false
        for (chapter in left) {
            if (stopped) return false
            when (step(chapter.id)) {
                Step.SETTLED -> {
                    store.settled(listOf(chapter.id))
                    done++
                }

                Step.GONE -> {
                    store.forget(chapter.id)
                    done++
                }

                Step.RETRY -> {
                    retry = true
                }

                Step.BLOCKED -> {}
            }
        }
        log.info("Download folders: $done chapters done, ${left.size - done} waiting")
        return retry
    }

    private fun schedule(delayMillis: Long) {
        if (stopped) return
        try {
            worker.schedule(
                {
                    val retry =
                        try {
                            unite()
                        } catch (failure: RuntimeException) {
                            report("library", "could not be put in order code=${failure.javaClass.simpleName}")
                            true
                        }
                    if (retry) schedule(retryMillis)
                },
                delayMillis,
                TimeUnit.MILLISECONDS,
            )
        } catch (_: RejectedExecutionException) {
            // Stopped meanwhile: the list keeps what is left for the next start.
        }
    }

    /** Puts one chapter in its folder and gives it the folder's series; what cannot be done is reported once. */
    private fun step(id: String): Step {
        val code =
            try {
                val chapter = downloads.downloaded(id) ?: return Step.GONE
                val folder = ensure(ownerOf(chapter), chapter.mangaTitle) ?: return Step.RETRY
                when (if (inPlace(chapter, folder)) ChapterMove.MOVED else guard.locked(id) { move(id, folder) }) {
                    null -> {
                        return Step.RETRY
                    }

                    ChapterMove.OCCUPIED -> {
                        report(id, "kept as it was code=OCCUPIED")
                        return Step.BLOCKED
                    }

                    ChapterMove.MISSING -> {
                        report(id, "has no files on the disk")
                        return Step.GONE
                    }

                    ChapterMove.MOVED -> {
                        return if (retitle(id, folder)) Step.SETTLED else Step.RETRY
                    }
                }
            } catch (error: FileFailure) {
                error.code
            } catch (error: IOException) {
                error.javaClass.simpleName
            } catch (error: UncheckedIOException) {
                error.javaClass.simpleName
            }
        if (!stopped) report(id, "kept as it was code=$code")
        return Step.RETRY
    }

    /**
     * Moves the output of downloaded chapter [id] to [folder] and its record after it; the caller holds
     * its guard. Null when it has to wait for a rewrite or its record changed meanwhile.
     */
    private fun move(
        id: String,
        folder: WorkFolder,
    ): ChapterMove? {
        val chapter = downloads.downloaded(id) ?: return ChapterMove.MISSING
        val previous = OutputLayoutBusinessService.place(chapter.relativePath, id, chapter.cbz) ?: return ChapterMove.OCCUPIED
        if (previous.folder == folder.name) return ChapterMove.MOVED
        if (files.rewriting(id)) return null
        val moved = files.move(chapter, folder.name)
        if (moved != ChapterMove.MOVED) return moved
        if (!downloads.moved(id, chapter.relativePath, previous.copy(folder = folder.name).relativePath)) return null
        files.removeEmpty(previous.folder)
        return moved
    }

    private fun retitle(
        id: String,
        folder: WorkFolder,
    ): Boolean {
        val chapter = downloads.downloaded(id) ?: return true
        if (chapter.mangaTitle == folder.series) return true
        val result = rewriter.retitle(chapter, folder.series) { stopped }
        return downloads.retitled(id, chapter.relativePath, folder.series, result.bytes)
    }

    /** The folder of [owner], recorded now when it has none: the one already on the disk with its id, else a new name. */
    private fun ensure(
        owner: WorkFolderOwner,
        title: String,
    ): WorkFolder? {
        store.folder(owner)?.let { return it }
        val current = (owner as? WorkFolderOwner.Library)?.let { store.title(it.libraryId) } ?: title
        val wanted = OutputLayoutBusinessService.folder(current, owner)
        val existing = files.endingWith(OutputLayoutBusinessService.suffix(owner)).firstOrNull()
        return store.create(WorkFolder(owner, existing ?: wanted.name, wanted.series))
    }

    private fun ownerOf(chapter: DownloadedChapter): WorkFolderOwner =
        chapter.libraryId?.let(WorkFolderOwner::Library) ?: store.owner(null, MangaIdentity(chapter.sourceId, chapter.mangaId))

    private fun inPlace(
        chapter: DownloadedChapter,
        folder: WorkFolder,
    ): Boolean = OutputLayoutBusinessService.place(chapter.relativePath)?.folder == folder.name

    /** One line per subject and message, however many times it is tried again. */
    private fun report(
        subject: String,
        message: String,
    ) {
        if (reported.add("$subject\u0000$message")) log.warn("Download folders: \"$subject\" $message")
    }

    private companion object {
        const val STOP_SECONDS = 30L
    }
}
