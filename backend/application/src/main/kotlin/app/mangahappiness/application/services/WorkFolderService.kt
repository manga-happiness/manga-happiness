package app.mangahappiness.application.services

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.ChapterMove
import app.mangahappiness.application.models.FolderRename
import app.mangahappiness.application.models.WorkFolderPlacement
import app.mangahappiness.application.ports.ChapterOutputRewrite
import app.mangahappiness.application.ports.DownloadProcessingActivity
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
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Keeps every downloaded chapter of a work in the one folder recorded for it, and every chapter in
 * it with the work name the folder has.
 *
 * Nothing pending is stored besides the renames people asked for: a chapter is out of place when its
 * recorded path is not in its work's folder, whatever put it there (the layout of earlier versions, a
 * work that entered the library, a restore), and carries another name when its record says so. So the
 * same steps unify the folders of an upgrade and keep them unified later, and an interrupted pass
 * resumes from the records.
 *
 * Invariants:
 * - A folder is renamed only while no output is being placed in it ([place]), holding the guards of
 *   its chapters, by one rename of the folder followed by one transaction. A rename that cannot
 *   happen leaves the folder and its records as they are, and is tried again.
 * - A chapter moves holding its guard, by one rename followed by one conditional update. An
 *   interruption in between is settled by the next look at that chapter ([settle]).
 * - Nothing is copied, overwritten or deleted, except old folders left empty.
 * - [lock] is taken before any chapter guard, and never while holding one.
 */
class WorkFolderService(
    private val store: WorkFolderStore,
    private val downloads: DownloadedChapterStore,
    private val files: WorkFolderFiles,
    private val guard: DownloadedChapterGuard,
    private val rewriter: ChapterOutputRewrite,
    private val processing: DownloadProcessingActivity = DownloadProcessingActivity { false },
    private val log: WorkLog = WorkLog.NONE,
    private val now: () -> Long = System::currentTimeMillis,
    private val retryMillis: Long = 60_000,
    private val reviewMillis: Long = 3_600_000,
) : WorkFolderPlaces {
    private val lock = ReentrantLock()

    /** Outputs being placed, by folder name; guarded by [lock]. */
    private val placed = HashMap<String, Int>()

    /** A rename done by [place], whose chapters may need the new work name. */
    @Volatile
    private var requested = true
    private var seen = -1L

    @Volatile
    private var stopped = false
    private var reviewAt = 0L
    private var deferred = false
    private val moves = ArrayDeque<String>()
    private val retitles = ArrayDeque<String>()
    private var moved = 0
    private var retitled = 0
    private var works = 0
    private val reported = HashSet<String>()

    /** Chapters a pass could not settle, which later passes try again without announcing them. */
    private val stuck = HashSet<String>()

    /**
     * The folder where an output of the source work [work] (of the library work [libraryId], when it
     * has one) is saved, named from [title] when the work has none yet. A pending rename happens
     * first when nothing else is being placed there. The caller closes the placement after the
     * downloaded chapter is registered.
     */
    override fun place(
        libraryId: String?,
        work: MangaIdentity,
        title: String,
    ): WorkFolderPlacement =
        lock.withLock {
            var folder = ensure(store.owner(libraryId, work), title) ?: checkNotNull(ensure(WorkFolderOwner.Source(work), title))
            if (folder.target != null && folder.name !in placed) {
                folder = rename(folder) ?: folder
                requested = true
            }
            placed.merge(folder.name, 1, Int::plus)
            WorkFolderPlacement(folder) { release(folder.name) }
        }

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

    /** Ends the pass in progress at the next chapter; the process or its database is about to stop. */
    fun stop() {
        stopped = true
    }

    /**
     * Finishes the renames a stop interrupted, and gives back its recorded name to a folder that has
     * another one on the disk (the database returned to an earlier state). Runs at startup, before
     * any request is served.
     */
    fun recover() =
        lock.withLock {
            store.pending().forEach(::rename)
            val present = files.names()
            for (folder in store.folders()) {
                if (folder.name in present || folder.owner !is WorkFolderOwner.Library) continue
                val stray = files.endingWith(OutputLayoutBusinessService.suffix(folder.owner)).firstOrNull() ?: continue
                try {
                    files.rename(stray, folder.name)
                } catch (failure: IOException) {
                    report(folder.name, "could not get its name back code=${failure.javaClass.simpleName}")
                }
            }
        }

    /**
     * Fixes the record of [chapter] when its output was moved and the stop or the reading came before
     * the record followed. Returns the chapter as it is recorded now when that is another place.
     */
    fun settle(chapter: DownloadedChapter): DownloadedChapter? {
        val current = guard.locked(chapter.id) { downloads.downloaded(chapter.id) } ?: return null
        if (current.relativePath != chapter.relativePath) return current
        return lock.withLock {
            val folder = store.folder(ownerOf(current)) ?: return null
            if (inPlace(current, folder)) return null
            try {
                guard.locked(current.id) { if (move(current.id, folder) == Step.DONE) downloads.downloaded(current.id) else null }
            } catch (_: IOException) {
                null
            }
        }
    }

    /**
     * One bounded step: the pending renames, then chapters out of place for at most [budgetMillis],
     * then one chapter that carries another work name. Does nothing until something changed or a review
     * is due. Returns whether work remains right now.
     */
    fun tick(budgetMillis: Long = 1_000): Boolean {
        if (stopped) return false
        if (moves.isEmpty() && retitles.isEmpty()) {
            val revision = store.revision()
            if (!requested && revision == seen && now() < reviewAt) return false
            requested = false
            seen = revision
            plan()
        }
        val until = now() + budgetMillis
        while (moves.isNotEmpty() && !stopped && now() < until) step(moves.removeFirst(), ::relocate)
        if (moves.isEmpty() && retitles.isNotEmpty() && !stopped && !processing.busy()) step(retitles.removeFirst(), ::retitle)
        if (moves.isEmpty() && retitles.isEmpty()) finish()
        return moves.isNotEmpty() || retitles.isNotEmpty()
    }

    /** Renames what is pending and lists the chapters out of place and those with another work name. */
    private fun plan() {
        deferred = false
        moved = 0
        retitled = 0
        lock.withLock { store.pending().forEach { if (it.name in placed || rename(it) == null) deferred = true } }
        val chapters = downloads.all()
        val unlinked = chapters.filter { it.libraryId == null }.map { MangaIdentity(it.sourceId, it.mangaId) }.distinct()
        val owners = unlinked.associateWith { store.owner(null, it) }
        val byOwner =
            chapters.groupBy { chapter ->
                chapter.libraryId?.let(WorkFolderOwner::Library) ?: owners.getValue(MangaIdentity(chapter.sourceId, chapter.mangaId))
            }
        val known = store.folders().associateBy { it.owner }.toMutableMap()
        val missing = byOwner.keys.filter { it !in known }
        val titles = store.titles(missing.filterIsInstance<WorkFolderOwner.Library>().map { it.libraryId })
        for (owner in missing) {
            val latest = byOwner.getValue(owner).maxBy { it.createdAt }.mangaTitle
            val title = (owner as? WorkFolderOwner.Library)?.let { titles[it.libraryId] } ?: latest
            lock.withLock { ensure(owner, title) }?.let { known[owner] = it }
        }
        works = 0
        for ((owner, owned) in byOwner) {
            val folder = known[owner] ?: continue
            val outside = owned.filterNot { inPlace(it, folder) }
            if (outside.isNotEmpty()) works++
            outside.mapTo(moves) { it.id }
            owned.filter { it.mangaTitle != folder.series }.mapTo(retitles) { it.id }
        }
        if (moves.any { it !in stuck }) {
            log.info(
                "Download folders: moving ${moves.size} chapters of $works works to the folder of their work",
            )
        }
        if (retitles.any { it !in stuck }) log.info("Download folders: ${retitles.size} chapters to update with the name of their work")
    }

    private fun finish() {
        if (moved > 0 || retitled > 0) {
            log.info("Download folders: moved $moved chapters and updated the work name of $retitled, pending=$deferred")
        }
        moved = 0
        retitled = 0
        reviewAt = now() + if (deferred) retryMillis else reviewMillis
    }

    /** Applies [action] to one chapter; what cannot be done now is reported once and left for the next pass. */
    private fun step(
        id: String,
        action: (String) -> Step,
    ) {
        val failure =
            try {
                if (action(id) != Step.LATER) return
                null
            } catch (error: FileFailure) {
                error.code
            } catch (error: IOException) {
                error.javaClass.simpleName
            } catch (error: UncheckedIOException) {
                error.javaClass.simpleName
            }
        if (stopped) return
        deferred = true
        stuck += id
        if (failure != null) report(id, "kept as it was code=$failure")
    }

    private fun relocate(id: String): Step =
        lock.withLock {
            val chapter = downloads.downloaded(id) ?: return Step.DONE
            val owner = ownerOf(chapter)
            val folder = store.folder(owner) ?: return Step.LATER
            if (inPlace(chapter, folder)) return Step.DONE
            guard.locked(id) { move(id, folder) }.also { if (it == Step.DONE) moved++ }
        }

    /** Moves the output of downloaded chapter [id] to [folder] and its record after it; the caller holds its guard. */
    private fun move(
        id: String,
        folder: WorkFolder,
    ): Step {
        val chapter = downloads.downloaded(id) ?: return Step.DONE
        val previous = OutputLayoutBusinessService.place(chapter.relativePath, id, chapter.cbz) ?: return Step.LATER
        if (previous.folder == folder.name) return Step.DONE
        if (files.rewriting(id)) return Step.LATER
        return when (files.move(chapter, folder.name)) {
            ChapterMove.MOVED -> {
                if (!downloads.moved(id, chapter.relativePath, previous.copy(folder = folder.name).relativePath)) return Step.LATER
                files.removeEmpty(previous.folder)
                Step.DONE
            }

            ChapterMove.OCCUPIED -> {
                report(id, "kept as it was code=OCCUPIED")
                Step.LATER
            }

            ChapterMove.MISSING -> {
                stuck += id
                report(id, "has no files on the disk")
                Step.SKIPPED
            }
        }
    }

    private fun retitle(id: String): Step {
        val chapter = downloads.downloaded(id) ?: return Step.DONE
        val folder = store.folder(ownerOf(chapter)) ?: return Step.LATER
        if (chapter.mangaTitle == folder.series) return Step.DONE
        if (!inPlace(chapter, folder)) return Step.LATER
        val result = rewriter.retitle(chapter, folder.series) { stopped }
        if (!downloads.retitled(id, chapter.relativePath, folder.series, result.bytes)) return Step.LATER
        retitled++
        return Step.DONE
    }

    /**
     * Finishes the pending rename of [folder] and returns it as it is now, or null when it has to wait.
     * The caller holds [lock] and nothing is being placed in the folder.
     */
    private fun rename(folder: WorkFolder): WorkFolder? {
        val target = folder.target ?: return folder
        val inside = downloads.all().filter { OutputLayoutBusinessService.place(it.relativePath)?.folder == folder.name }.map { it.id }
        return try {
            guard.locked(inside) {
                if (target.name != folder.name && inside.any(files::rewriting)) return@locked null
                val outcome = if (target.name == folder.name) FolderRename.RENAMED else renameOnDisk(folder, target.name)
                if (store.renamed(folder, movedPaths = outcome != FolderRename.BOTH)) {
                    folder.copy(name = target.name, series = target.series, target = null)
                } else {
                    // Another name was asked for meanwhile: the folder goes back, and the next pass takes the new one.
                    if (outcome == FolderRename.RENAMED && target.name != folder.name) files.rename(target.name, folder.name)
                    null
                }
            }
        } catch (failure: IOException) {
            report(folder.name, "could not be renamed code=${failure.javaClass.simpleName}")
            null
        } catch (failure: FileFailure) {
            report(folder.name, "could not be renamed code=${failure.code}")
            null
        }
    }

    /** Renames [folder] on the disk, found by its work's id when a stop left it under an intermediate name. */
    private fun renameOnDisk(
        folder: WorkFolder,
        target: String,
    ): FolderRename {
        val outcome = files.rename(folder.name, target)
        if (outcome != FolderRename.ABSENT) return outcome
        val stray = files.endingWith(OutputLayoutBusinessService.suffix(folder.owner)).firstOrNull { it != target } ?: return outcome
        return files.rename(stray, target)
    }

    /** The folder of [owner], recorded now when it has none: the one already on the disk with its id, else a new name. */
    private fun ensure(
        owner: WorkFolderOwner,
        title: String,
    ): WorkFolder? {
        store.folder(owner)?.let { return it }
        val current = (owner as? WorkFolderOwner.Library)?.let { store.titles(listOf(it.libraryId))[it.libraryId] } ?: title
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

    private fun release(name: String) =
        lock.withLock {
            val left = (placed[name] ?: 0) - 1
            if (left > 0) placed[name] = left else placed.remove(name)
            Unit
        }

    /** One line per subject and message, however many times it is tried again. */
    private fun report(
        subject: String,
        message: String,
    ) {
        if (reported.add("$subject\u0000$message")) log.warn("Download folders: \"$subject\" $message")
    }

    private enum class Step { DONE, SKIPPED, LATER }
}
