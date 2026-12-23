package app.mangahappiness.application.services

import app.mangahappiness.application.ChapterImportFailure
import app.mangahappiness.application.ChapterImportFiles
import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.AdoptionOutcome
import app.mangahappiness.application.models.ImportBatchView
import app.mangahappiness.application.models.ImportDraftsView
import app.mangahappiness.application.models.ImportElsewhere
import app.mangahappiness.application.models.ImportHistoryView
import app.mangahappiness.application.models.ImportItemCounts
import app.mangahappiness.application.models.ImportLimits
import app.mangahappiness.application.models.ImportMoveOutcome
import app.mangahappiness.application.models.ImportPendingSpace
import app.mangahappiness.application.models.ImportSessionView
import app.mangahappiness.application.models.ImportWork
import app.mangahappiness.application.models.ImportWorkChapter
import app.mangahappiness.application.models.ReceivedImportFile
import app.mangahappiness.application.models.StagedImportItem
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.ChapterImportSettingsStore
import app.mangahappiness.application.stores.ChapterImportStore
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.imports.AssignmentOrigin
import app.mangahappiness.domain.models.imports.ChapterImportItem
import app.mangahappiness.domain.models.imports.ChapterImportSession
import app.mangahappiness.domain.models.imports.ImportAssignment
import app.mangahappiness.domain.models.imports.ImportDetection
import app.mangahappiness.domain.models.imports.ImportOutcome
import app.mangahappiness.domain.models.imports.ImportResult
import app.mangahappiness.domain.models.imports.ImportSessionState
import app.mangahappiness.domain.models.imports.ImportSettings
import app.mangahappiness.domain.models.imports.LocalChapterDraft
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.services.ChapterImportBusinessService
import app.mangahappiness.domain.services.ChapterListBusinessService
import app.mangahappiness.domain.services.WorkNsfwBusinessService
import java.io.IOException
import java.io.InputStream
import java.io.UncheckedIOException
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The chapter import of curators and administrators. Each user keeps private drafts that receive
 * files, are analyzed into items and reviewed; confirming a draft puts it at the end of the one
 * server queue, which applies one import at a time through [ChapterAdoptionService] and keeps every
 * finished import in the history with its report. Curators and administrators share the queue and
 * the history: they pause, resume, cancel and move any import of it. The analysis runs in its own
 * [analyzer], so a draft never waits for the queue; the queue runs in [worker], and a pause or a
 * cancellation of the import being applied takes effect once its current chapter ends. Every change
 * is checked against the stored revision, under a lock per session so concurrent requests never
 * interleave, and every visible change calls [changed].
 */
class ChapterImportService(
    private val store: ChapterImportStore,
    private val files: ChapterImportFiles,
    private val adoption: ChapterAdoptionService,
    private val library: LibraryRepository,
    private val reader: ChapterOutputReader,
    /** Item count and expiry; the upload limits come from [settings] when it is given. */
    private val defaults: ImportLimits = ImportLimits(),
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    /** The one thread that applies the queue. */
    private val worker: ExecutorService = singleThread("manga-chapter-import"),
    private val failed: (sessionId: String, failure: Exception) -> Unit = { _, _ -> },
    private val settings: ChapterImportSettingsStore? = null,
    /** The zone of the import day a local chapter is released on. */
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** The thread that analyzes drafts. */
    private val analyzer: ExecutorService = singleThread("manga-chapter-import-analysis"),
    /** The username of a user ID, for the owner of each import. */
    private val usernames: (String) -> String? = { null },
    /** Called after every change other tabs should see. */
    private val changed: () -> Unit = {},
) : AutoCloseable {
    private val locks = ConcurrentHashMap<String, Any>()
    private val dispatching = AtomicBoolean(false)

    /** The session the queue is applying now, if any. */
    @Volatile private var applying: String? = null

    @Volatile private var closed = false

    /** Bytes the uploads streaming now may still write, guarded by [reservationLock]. */
    private var reserved = 0L
    private val reservationLock = Any()

    private fun LibraryEntry.title(): String = snapshot.details.manga.title

    /** The published limits: the upload limits administrators configured, the item count and expiry. */
    fun limits(): ImportLimits {
        val configured = settings?.importSettings() ?: return defaults
        return defaults.copy(
            maxFileBytes = configured.maxFileBytes,
            maxSessionBytes = configured.maxSessionBytes,
            maxFiles = configured.maxFiles,
            maxPendingBytes = configured.maxPendingBytes,
        )
    }

    fun importSettings(): ImportSettings =
        settings?.importSettings()
            ?: ImportSettings(defaults.maxFileBytes, defaults.maxSessionBytes, defaults.maxFiles, defaults.maxPendingBytes)

    /**
     * Saves new upload limits; uploads already stored are kept, even beyond a lower limit. Without
     * [maxPendingBytes] the current pending limit is kept, raised to the session limit when needed.
     * Fails with `INVALID_IMPORT_SETTINGS` when they are out of range.
     */
    fun saveImportSettings(
        maxFileBytes: Long,
        maxSessionBytes: Long,
        maxFiles: Int,
        maxPendingBytes: Long? = null,
    ): ImportSettings {
        val store = checkNotNull(settings) { "Import settings are not stored" }
        val value =
            try {
                ImportSettings(
                    maxFileBytes,
                    maxSessionBytes,
                    maxFiles,
                    maxPendingBytes ?: maxOf(store.importSettings().maxPendingBytes, maxSessionBytes),
                )
            } catch (_: IllegalArgumentException) {
                throw ChapterImportFailure(ChapterImportFailure.INVALID_SETTINGS)
            }
        store.saveImportSettings(value)
        return value
    }

    /** Starts a new draft of [owner], next to any other draft they keep. */
    fun start(owner: String): ImportSessionView {
        val time = now()
        val session =
            ChapterImportSession(
                newId(),
                owner,
                ImportSessionState.UPLOADING,
                createdAt = time,
                updatedAt = time,
                expiresAt = time + defaults.expiryMillis,
            )
        store.create(session)
        changed()
        return view(session)
    }

    /** A session the caller may see: their own draft, or any import of the queue or the history. */
    fun session(
        user: String,
        id: String,
    ): ImportSessionView = view(visible(user, id))

    /**
     * Streams one file of the upload. A declared length or a stream beyond the file limit fails with
     * `IMPORT_FILE_TOO_LARGE`, beyond what is left of the session with `IMPORT_SESSION_TOO_LARGE`,
     * and a file beyond the count with `IMPORT_TOO_MANY_FILES`, each carrying the published limit.
     */
    fun upload(
        owner: String,
        id: String,
        path: String,
        declaredLength: Long?,
        input: InputStream,
    ): ReceivedImportFile {
        val session = owned(owner, id)
        if (session.state != ImportSessionState.UPLOADING) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
        val limits = limits()
        if (declaredLength != null && declaredLength > limits.maxFileBytes) {
            throw ChapterImportFailure(ChapterImportFailure.FILE_TOO_LARGE, limits.maxFileBytes)
        }
        val remaining = limits.maxSessionBytes - session.uploadedBytes
        if (remaining <= 0 || (declaredLength != null && declaredLength > remaining)) {
            throw ChapterImportFailure(ChapterImportFailure.SESSION_TOO_LARGE, limits.maxSessionBytes)
        }
        if (session.uploadedFiles >=
            limits.maxFiles
        ) {
            throw ChapterImportFailure(ChapterImportFailure.TOO_MANY_FILES, limits.maxFiles.toLong())
        }
        val reservation = reserve(owner, limits, declaredLength ?: minOf(limits.maxFileBytes, remaining))
        try {
            val bySpace = reservation.bytes < minOf(limits.maxFileBytes, remaining)
            return received(owner, id, path, input, limits, minOf(limits.maxFileBytes, remaining, reservation.bytes), reservation, bySpace)
        } finally {
            synchronized(reservationLock) { reserved -= reservation.bytes }
        }
    }

    /** What an upload reserved of the pending space, and the space it saw when it did. */
    private class Reservation(
        val bytes: Long,
        val space: ImportPendingSpace,
    )

    /**
     * Reserves up to [wanted] bytes of the space every pending import shares for one upload, counting
     * the stored uploads and the ones streaming now. Fails with `IMPORT_PENDING_SPACE_FULL` when
     * nothing is left or a declared length does not fit.
     */
    private fun reserve(
        owner: String,
        limits: ImportLimits,
        wanted: Long,
    ): Reservation =
        synchronized(reservationLock) {
            val space = store.pendingSpace(owner)
            val available = limits.maxPendingBytes - space.total - reserved
            if (available <= 0 || wanted > available) throw pendingFull(limits, space)
            reserved += wanted
            Reservation(wanted, space)
        }

    private fun pendingFull(
        limits: ImportLimits,
        space: ImportPendingSpace,
    ) = ChapterImportFailure(
        ChapterImportFailure.PENDING_SPACE_FULL,
        limits.maxPendingBytes,
        draftBytes = space.ownDrafts,
        otherBytes = space.total - space.ownDrafts,
    )

    private fun received(
        owner: String,
        id: String,
        path: String,
        input: InputStream,
        limits: ImportLimits,
        maximum: Long,
        reservation: Reservation,
        /** Whether the pending space, not the file or session limit, is what bounds [maximum]. */
        bySpace: Boolean,
    ): ReceivedImportFile {
        val received =
            try {
                files.receive(id, path, input, maximum)
            } catch (failure: IOException) {
                // The browser stopped sending (a cancelled upload) or the disk failed; nothing was kept.
                throw ChapterImportFailure(ChapterImportFailure.UPLOAD_INCOMPLETE).apply { initCause(failure) }
            } catch (failure: UncheckedIOException) {
                throw ChapterImportFailure(ChapterImportFailure.UPLOAD_INCOMPLETE).apply { initCause(failure) }
            } catch (failure: FileFailure) {
                throw ChapterImportFailure(ChapterImportFailure.STORAGE_UNAVAILABLE).apply { initCause(failure) }
            } catch (failure: ChapterImportFailure) {
                if (failure.code == ChapterImportFailure.FILE_TOO_LARGE && maximum < limits.maxFileBytes) {
                    // The file did not fit what was left: of the pending space when that was the smaller part.
                    if (bySpace) throw pendingFull(limits, reservation.space)
                    throw ChapterImportFailure(ChapterImportFailure.SESSION_TOO_LARGE, limits.maxSessionBytes)
                }
                throw failure
            }
        locked(id) {
            repeat(RETRIES) {
                val current = owned(owner, id)
                if (current.state != ImportSessionState.UPLOADING) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
                val counted =
                    touched(current).copy(
                        uploadedFiles = current.uploadedFiles + if (received.replacedBytes == null) 1 else 0,
                        uploadedBytes = (current.uploadedBytes + received.bytes - (received.replacedBytes ?: 0)).coerceAtLeast(0),
                    )
                if (store.update(counted)) return@locked
            }
            throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
        }
        changed()
        return received
    }

    /** Ends the upload and starts the analysis in the background; the session shows `ANALYZING` until it is ready. */
    fun analyze(
        owner: String,
        id: String,
    ): ImportSessionView =
        locked(id) {
            val session = owned(owner, id)
            if (session.state != ImportSessionState.UPLOADING) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
            val staged = storage { files.items(id) }
            if (session.uploadedFiles == 0 || staged.isEmpty()) throw ChapterImportFailure(ChapterImportFailure.NO_FILES)
            if (staged.size > defaults.maxItems) throw ChapterImportFailure(ChapterImportFailure.TOO_MANY_ITEMS, defaults.maxItems.toLong())
            val analyzing = save(touched(session).copy(state = ImportSessionState.ANALYZING))
            analyzer.execute { analysis(id) }
            view(analyzing)
        }.also { changed() }

    /** The library works items can be assigned to, by title. */
    fun works(): List<ImportWork> =
        library
            .library()
            .map {
                ImportWork(
                    it.libraryId,
                    it.snapshot.details.manga.title,
                    it.canonicalSourceId,
                    WorkNsfwBusinessService.effective(it),
                    it.metadata.alternativeTitles,
                )
            }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })

    /** The durable chapter list of a library work, with whether each chapter has a download. */
    fun chapters(libraryId: String): List<ImportWorkChapter> {
        val entry = library.entryById(libraryId) ?: throw ChapterImportFailure(ChapterImportFailure.WORK_NOT_IN_LIBRARY)
        return entry.chapters.map { chapter -> workChapter(entry, chapter.id, validate = false) }
    }

    /** Points [itemIds] at the library work [libraryId]; each chapter is matched by its number. */
    fun assign(
        owner: String,
        id: String,
        itemIds: List<String>,
        libraryId: String,
    ): ImportSessionView =
        review(owner, id) { items ->
            val entry = library.entryById(libraryId) ?: throw ChapterImportFailure(ChapterImportFailure.WORK_NOT_IN_LIBRARY)
            selected(items, itemIds, valid = true).map { ChapterImportBusinessService.assignWork(it, entry) }
        }

    /** Accepts the suggested work of each of [itemIds] that has one, matching the chapter by number. */
    fun acceptSuggestions(
        owner: String,
        id: String,
        itemIds: List<String>,
    ): ImportSessionView =
        review(owner, id) { items ->
            val accepted =
                selected(items, itemIds, valid = true).mapNotNull { item ->
                    val entry = item.suggestedLibraryId?.let(library::entryById) ?: return@mapNotNull null
                    ChapterImportBusinessService.assignWork(item, entry)
                }
            if (accepted.isEmpty()) throw ChapterImportFailure(ChapterImportFailure.NO_SUGGESTION)
            accepted
        }

    /** Puts the chapter [chapterId] of the item's work (or of [libraryId]) on [itemId]; the choice is kept. */
    fun chooseChapter(
        owner: String,
        id: String,
        itemId: String,
        libraryId: String?,
        chapterId: String,
    ): ImportSessionView =
        review(owner, id) { items ->
            val item = selected(items, listOf(itemId), valid = true).single()
            val work = libraryId ?: item.assignment?.libraryId ?: throw ChapterImportFailure(ChapterImportFailure.WORK_NOT_IN_LIBRARY)
            val entry = library.entryById(work) ?: throw ChapterImportFailure(ChapterImportFailure.WORK_NOT_IN_LIBRARY)
            if (entry.chapter(chapterId) == null) throw ChapterImportFailure(ChapterImportFailure.CHAPTER_NOT_IN_LIST)
            listOf(ChapterImportBusinessService.chooseChapter(item, entry, chapterId))
        }

    /**
     * Puts on [itemId] a local chapter of the item's work (or of [libraryId]) numbered [number] and
     * named [name], for a chapter its source does not list; the choice is kept. Fails with
     * `IMPORT_INVALID_LOCAL_CHAPTER` for a blank or too long name, or a number that is not a plain
     * non-negative decimal.
     */
    fun chooseLocal(
        owner: String,
        id: String,
        itemId: String,
        libraryId: String?,
        number: String?,
        name: String,
    ): ImportSessionView {
        val written = number?.trim()?.takeIf { it.isNotEmpty() }
        if (written != null &&
            ChapterNumber.ofSource(written) == null
        ) {
            throw ChapterImportFailure(ChapterImportFailure.INVALID_LOCAL_CHAPTER)
        }
        val draft =
            try {
                LocalChapterDraft(written, name.trim())
            } catch (_: IllegalArgumentException) {
                throw ChapterImportFailure(ChapterImportFailure.INVALID_LOCAL_CHAPTER)
            }
        return review(owner, id) { items ->
            val item = selected(items, listOf(itemId), valid = true).single()
            val work = libraryId ?: item.assignment?.libraryId ?: throw ChapterImportFailure(ChapterImportFailure.WORK_NOT_IN_LIBRARY)
            val entry = library.entryById(work) ?: throw ChapterImportFailure(ChapterImportFailure.WORK_NOT_IN_LIBRARY)
            listOf(ChapterImportBusinessService.chooseLocal(item, entry, draft))
        }
    }

    /** Takes the work and chapter off [itemIds], leaving them pending. */
    fun clear(
        owner: String,
        id: String,
        itemIds: List<String>,
    ): ImportSessionView = review(owner, id) { items -> selected(items, itemIds, valid = false).map { it.copy(assignment = null) } }

    /** Marks or unmarks [itemIds] for import; an invalid item can never be marked. */
    fun mark(
        owner: String,
        id: String,
        itemIds: List<String>,
        marked: Boolean,
    ): ImportSessionView =
        review(owner, id) { items ->
            selected(items, itemIds, valid = marked).map { it.copy(marked = marked) }
        }

    /** Whether the confirmation replaces downloads of the same number; off unless the user turns it on. */
    fun replaceExisting(
        owner: String,
        id: String,
        replace: Boolean,
    ): ImportSessionView =
        locked(id) {
            val session = owned(owner, id)
            if (session.state != ImportSessionState.REVIEW) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
            view(save(touched(session).copy(replaceExisting = replace)))
        }

    /**
     * Puts the reviewed draft at the end of the server queue with the session's replacement option;
     * refused with `IMPORT_NOT_CONFIRMABLE` while an item is pending, two items conflict or nothing
     * is marked.
     */
    fun confirm(
        owner: String,
        id: String,
        replace: Boolean,
    ): ImportSessionView {
        locked(id) {
            val session = owned(owner, id)
            if (session.state != ImportSessionState.REVIEW) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
            if (ChapterImportBusinessService
                    .blockers(
                        store.items(id),
                    ).isNotEmpty()
            ) {
                throw ChapterImportFailure(ChapterImportFailure.NOT_CONFIRMABLE)
            }
            val reviewed = save(touched(session).copy(replaceExisting = replace))
            if (!store.enqueue(reviewed, now())) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
        }
        changed()
        wake()
        return session(owner, id)
    }

    /** Discards a draft that is not being analyzed: its files are deleted and no download is created. */
    fun discard(
        owner: String,
        id: String,
    ) {
        locked(id) {
            val session = owned(owner, id)
            if (!session.state.expires) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
            discardNow(session)
        }
        changed()
    }

    /** The queue in the order it applies imports: the one being applied first, then the others by position. */
    fun queue(): List<ImportBatchView> = batches(orderedQueue())

    /** One page (from 1, [size] from 1 to 100) of the history, newest finished first. */
    fun history(
        page: Int,
        size: Int,
    ): ImportHistoryView {
        if (page < 1 || size !in 1..MAX_PAGE_SIZE) throw ChapterImportFailure(ChapterImportFailure.INVALID_PAGE)
        val stored = store.history(page, size)
        return ImportHistoryView(batches(stored.sessions), stored.total)
    }

    /** The drafts of [owner], newest first, with the space they and every pending import take. */
    fun drafts(owner: String): ImportDraftsView =
        ImportDraftsView(batches(store.drafts(owner)), store.pendingSpace(owner), limits().maxPendingBytes)

    /**
     * Pauses an import of the queue that is waiting or being applied; the one being applied stops
     * after its current chapter. It keeps its place in the queue.
     */
    fun pause(id: String) {
        transition(id) { session ->
            if (!session.state.pausable) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
            session.copy(state = ImportSessionState.PAUSED, updatedAt = now())
        }
        changed()
    }

    /** Puts a paused import back in the queue at its place, never interrupting the one being applied. */
    fun resume(id: String) {
        transition(id) { session ->
            if (session.state != ImportSessionState.PAUSED) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
            session.copy(state = ImportSessionState.QUEUED, updatedAt = now())
        }
        changed()
        wake()
    }

    /**
     * Cancels an import of the queue. The chapters it imported stay imported; the rest is reported as
     * cancelled and its files are deleted, after its current chapter when it is being applied.
     */
    fun cancel(id: String) {
        val cancelled =
            transition(id) { session ->
                if (!session.state.cancellable) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
                val time = now()
                session.copy(
                    state = ImportSessionState.CANCELLED,
                    queuePosition = null,
                    finishedAt = time,
                    updatedAt = time,
                    uploadedFiles = 0,
                    uploadedBytes = 0,
                )
            }
        // The queue completes the one it is applying once its current chapter ends.
        if (applying != id) finishCancellation(cancelled)
        changed()
    }

    /**
     * Moves an import of the queue right after [after], or to the start when [after] is null; the one
     * being applied stays first. Fails with `IMPORT_QUEUE_CHANGED` when either left the queue, and
     * with `IMPORT_INVALID_STATE` for the import being applied.
     */
    fun move(
        id: String,
        after: String?,
    ) {
        when (store.move(id, after)) {
            ImportMoveOutcome.MOVED -> changed()
            ImportMoveOutcome.CHANGED -> throw ChapterImportFailure(ChapterImportFailure.QUEUE_CHANGED)
            ImportMoveOutcome.RUNNING -> throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
        }
    }

    /** Pauses, resumes or cancels every import of the queue the action applies to; returns how many changed. */
    fun changeAll(action: QueueAction): Int {
        var count = 0
        for (session in store.queue()) {
            val applies =
                when (action) {
                    QueueAction.PAUSE -> session.state.pausable
                    QueueAction.RESUME -> session.state == ImportSessionState.PAUSED
                    QueueAction.CANCEL -> session.state.cancellable
                }
            if (!applies) continue
            try {
                when (action) {
                    QueueAction.PAUSE -> pause(session.id)
                    QueueAction.RESUME -> resume(session.id)
                    QueueAction.CANCEL -> cancel(session.id)
                }
                count++
            } catch (_: ChapterImportFailure) {
                // It changed meanwhile: another request or the queue moved it on.
            }
        }
        return count
    }

    /** The actions on the whole queue. */
    enum class QueueAction {
        PAUSE,
        RESUME,
        CANCEL,
    }

    /** Removes a finished import from the history and the files it kept; the chapters it imported stay downloaded. */
    fun removeFromHistory(id: String) {
        val session = store.session(id)?.takeIf { !it.state.draft && it.state != ImportSessionState.DISCARDED }
        if (session == null) throw ChapterImportFailure(ChapterImportFailure.SESSION_NOT_FOUND)
        if (!session.state.finished || !store.removeFinished(id)) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
        runCatching { files.discard(id) }
        changed()
    }

    /** Removes every finished import from the history with the files they kept, and returns how many. */
    fun clearHistory(): Int {
        val removed = store.clearHistory()
        removed.forEach { id -> runCatching { files.discard(id) } }
        if (removed.isNotEmpty()) changed()
        return removed.size
    }

    /** Whether a finished import can import its failed chapters again: it kept their files. */
    fun retryable(session: ChapterImportSession): Boolean = session.state == ImportSessionState.DONE && session.uploadedFiles > 0

    /**
     * Puts a finished import back at the end of the queue with only the chapters that failed, from
     * the files it kept, with its replacement option. Fails with `IMPORT_INVALID_STATE` when nothing
     * failed or its files were not kept.
     */
    fun retry(id: String) {
        locked(id) {
            val session = store.session(id)
            if (session == null || session.state.draft || session.state == ImportSessionState.DISCARDED) {
                throw ChapterImportFailure(ChapterImportFailure.SESSION_NOT_FOUND)
            }
            val failed = store.items(id).filter { it.result?.outcome == ImportOutcome.FAILED }
            if (!retryable(session) || failed.isEmpty()) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
            // Under the session's lock, so the queue takes it only once its failed chapters wait again.
            if (!store.enqueue(session, now())) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
            store.updateItems(failed.map { it.copy(result = null, adoptionJobId = null) })
        }
        changed()
        wake()
    }

    /**
     * Discards drafts without activity past their expiry (never one being analyzed, nor an import of
     * the queue) and deletes session folders no open session keeps. Returns how many drafts expired.
     */
    fun expire(): Int {
        var expired = 0
        val time = now()
        for (session in store.sessions()) {
            if (session.expiresAt > time || !session.state.expires) continue
            locked(session.id) {
                val current = store.session(session.id) ?: return@locked
                if (current.state.expires && current.expiresAt <= now()) {
                    discardNow(current)
                    expired++
                }
            }
        }
        if (expired > 0) changed()
        val kept = store.sessions().filter { it.state.open || retryable(it) }.mapTo(mutableSetOf()) { it.id }
        for (folder in files.sessions()) {
            if (folder !in kept) {
                runCatching {
                    locked(folder) {
                        val session = store.session(folder)
                        if (session == null || !(session.state.open || retryable(session))) files.discard(folder)
                    }
                }
            }
        }
        return expired
    }

    /**
     * Continues what a restart interrupted: analyses run again, an import an earlier process was
     * applying goes back to its place in the queue, a cancellation completes, and the queue starts.
     */
    fun recover() {
        for (session in store.sessions()) {
            when (session.state) {
                ImportSessionState.ANALYZING -> {
                    analyzer.execute { analysis(session.id) }
                }

                ImportSessionState.APPLYING -> {
                    try {
                        transition(session.id) { current ->
                            current.takeIf { it.state == ImportSessionState.APPLYING }?.copy(state = ImportSessionState.QUEUED)
                        }
                    } catch (failure: ChapterImportFailure) {
                        failed(session.id, failure)
                    }
                }

                ImportSessionState.CANCELLED -> {
                    if (store.items(session.id).any { it.result == null }) finishCancellation(session)
                }

                else -> {}
            }
        }
        wake()
    }

    override fun close() {
        closed = true
        worker.shutdownNow()
        analyzer.shutdownNow()
        worker.awaitTermination(5, TimeUnit.SECONDS)
        analyzer.awaitTermination(5, TimeUnit.SECONDS)
    }

    /** Starts the queue unless it is already running; it then takes every waiting import in order. */
    private fun wake() {
        if (closed || !dispatching.compareAndSet(false, true)) return
        try {
            worker.execute(::dispatch)
        } catch (_: RejectedExecutionException) {
            dispatching.set(false)
        }
    }

    private fun dispatch() {
        try {
            while (!closed) {
                val taken = take() ?: break
                try {
                    application(taken)
                } finally {
                    applying = null
                }
                changed()
            }
        } catch (failure: Exception) {
            failed("queue", failure)
        } finally {
            dispatching.set(false)
        }
        // An import resumed or confirmed while the loop was ending would otherwise wait for the next one.
        if (!closed && runCatching { store.queue().any { it.state == ImportSessionState.QUEUED } }.getOrDefault(false)) wake()
    }

    /** Takes the first waiting import of the queue as `APPLYING` with a new attempt, or null when none waits. */
    private fun take(): ChapterImportSession? {
        repeat(RETRIES) {
            val next = store.queue().firstOrNull { it.state == ImportSessionState.QUEUED } ?: return null
            // The import being applied holds the first place, so a pause leaves it where it was shown.
            store.move(next.id, null)
            val taken =
                locked(next.id) {
                    val current = store.session(next.id)?.takeIf { it.state == ImportSessionState.QUEUED }
                    val started = current?.copy(state = ImportSessionState.APPLYING, attempt = current.attempt + 1, updatedAt = now())
                    if (started != null && store.update(started)) {
                        applying = started.id
                        started.copy(revision = started.revision + 1)
                    } else {
                        null
                    }
                }
            if (taken != null) return taken
        }
        return null
    }

    private fun analysis(id: String) {
        try {
            val session = store.session(id)?.takeIf { it.state == ImportSessionState.ANALYZING } ?: return
            val entries = library.library()
            val items = files.items(id).take(defaults.maxItems).mapIndexed { index, staged -> analyzed(session, index, staged, entries) }
            locked(id) {
                val current = store.session(id)?.takeIf { it.state == ImportSessionState.ANALYZING } ?: return@locked
                store.replaceItems(id, items)
                save(touched(current).copy(state = ImportSessionState.REVIEW))
            }
        } catch (failure: Exception) {
            failed(id, failure)
            // Back to the upload, so the user can analyze again or discard; the files are kept.
            runCatching {
                locked(id) {
                    store
                        .session(
                            id,
                        )?.takeIf { it.state == ImportSessionState.ANALYZING }
                        ?.let { save(it.copy(state = ImportSessionState.UPLOADING)) }
                }
            }
        }
    }

    /**
     * One item as the analysis reads it: a valid platform manifest naming a chapter of a library work
     * assigns it; otherwise it stays pending with the work suggested by `ComicInfo.xml` or the Mihon
     * layout, never assigned by a suggestion.
     */
    private fun analyzed(
        session: ChapterImportSession,
        position: Int,
        staged: StagedImportItem,
        entries: List<LibraryEntry>,
    ): ChapterImportItem {
        val inspection = files.inspect(session.id, staged)
        val mihon = ChapterImportBusinessService.mihonLayout(staged.path, staged.kind)
        val detection =
            ImportDetection(
                inspection.identity,
                inspection.comicSeries,
                inspection.comicNumber,
                mihon?.first,
                mihon?.second ?: ChapterImportBusinessService.itemName(staged.path, staged.kind),
                inspection.comicTitle,
            )
        val item =
            ChapterImportItem(
                newId(),
                session.id,
                position,
                staged.path,
                staged.kind,
                staged.bytes,
                inspection.imageCount,
                inspection.invalidReason,
                detection,
            )
        if (!item.valid) return item
        val pending = item.copy(marked = true, suggestionLayer = ChapterImportBusinessService.layer(item))
        inspection.identity?.let { identity ->
            val entry = runCatching { library.entry(MangaIdentity(identity.sourceId, identity.mangaId)) }.getOrNull()
            if (entry != null) {
                // By chapter key first; a chapter the source reposted under another ID goes into the version listed now.
                val current = ChapterImportBusinessService.manifestChapter(entry, identity)
                if (current != null) {
                    return pending.copy(
                        suggestedLibraryId = entry.libraryId,
                        assignment = ImportAssignment(entry.libraryId, current.id, AssignmentOrigin.MANIFEST),
                    )
                }
                // Another chapter with its number is only suggested: an unknown chapter never decides it.
                val number = ChapterImportBusinessService.number(pending, ChapterImportBusinessService.titleIn(pending, entry))
                val listed = ChapterImportBusinessService.matchChapter(entry, number)
                if (listed != null) return pending.copy(suggestedLibraryId = entry.libraryId)
                // The manifest names this work, whose list has no chapter with its number: a local chapter keeps it.
                val local = ChapterImportBusinessService.localDraft(pending, number)
                return pending.copy(
                    suggestedLibraryId = entry.libraryId,
                    assignment = ImportAssignment(entry.libraryId, null, AssignmentOrigin.MANIFEST, local = local),
                )
            }
        }
        val suggestion = ChapterImportBusinessService.suggestWork(pending, entries) ?: return pending
        return pending.copy(suggestedLibraryId = suggestion.first, suggestionLayer = suggestion.second)
    }

    /**
     * Applies the items of [taken] without a result, one by one, while it is still the same attempt
     * being applied: a pause or a cancellation stops it before the next item.
     */
    private fun application(taken: ChapterImportSession) {
        try {
            for (item in store.items(taken.id)) {
                if (item.result != null) continue
                val current = store.session(taken.id) ?: return
                if (current.state != ImportSessionState.APPLYING || current.attempt != taken.attempt || closed) break
                val result =
                    when {
                        !item.valid -> ImportResult(ImportOutcome.INVALID, item.invalidReason)
                        !item.marked -> ImportResult(ImportOutcome.SKIPPED, NOT_SELECTED)
                        else -> applied(current, item)
                    }
                // Recorded whatever happened to the session meanwhile, so a chapter is never imported twice.
                store.updateItems(listOf(item.copy(result = result, adoptionJobId = null)))
                changed()
            }
            if (!closed) finish(taken)
        } catch (failure: Exception) {
            failed(taken.id, failure)
            // Paused, so it does not hold the queue; resuming it tries again. A shutdown leaves it to the restart.
            if (!closed) {
                runCatching {
                    transition(taken.id) { current ->
                        current
                            .takeIf { it.state == ImportSessionState.APPLYING && it.attempt == taken.attempt }
                            ?.copy(state = ImportSessionState.PAUSED, updatedAt = now())
                    }
                }
            }
        }
    }

    /** Ends the attempt [taken]: reported when it applied every item, completed when it was cancelled meanwhile. */
    private fun finish(taken: ChapterImportSession) {
        val finished =
            locked(taken.id) {
                val current = store.session(taken.id)?.takeIf { it.attempt == taken.attempt }
                when (current?.state) {
                    ImportSessionState.APPLYING -> {
                        // The files go before the report shows; those of failed items stay for a retry.
                        val failed = store.items(current.id).filter { it.result?.outcome == ImportOutcome.FAILED }
                        val kept =
                            if (failed.isEmpty()) {
                                false
                            } else {
                                runCatching {
                                    files.keep(
                                        current.id,
                                        failed.mapTo(mutableSetOf()) { it.path },
                                    )
                                }.isSuccess
                            }
                        if (!kept) runCatching { files.discard(current.id) }
                        save(
                            touched(current).copy(
                                state = ImportSessionState.DONE,
                                queuePosition = null,
                                finishedAt = now(),
                                uploadedFiles = if (kept) failed.size else 0,
                                uploadedBytes = if (kept) failed.sumOf { it.bytes } else 0,
                            ),
                        )
                    }

                    ImportSessionState.CANCELLED -> {
                        current
                    }

                    else -> {
                        null
                    }
                }
            } ?: return
        if (finished.state == ImportSessionState.CANCELLED) finishCancellation(finished)
    }

    /** Reports the items a cancellation left as cancelled (or skipped and invalid, as before) and deletes the files. */
    private fun finishCancellation(session: ChapterImportSession) {
        val left =
            store.items(session.id).filter { it.result == null }.map { item ->
                val result =
                    when {
                        !item.valid -> ImportResult(ImportOutcome.INVALID, item.invalidReason)
                        !item.marked -> ImportResult(ImportOutcome.SKIPPED, NOT_SELECTED)
                        else -> ImportResult(ImportOutcome.CANCELLED, CANCELLED)
                    }
                item.copy(result = result, adoptionJobId = null)
            }
        store.updateItems(left)
        runCatching { files.discard(session.id) }
    }

    private fun applied(
        session: ChapterImportSession,
        item: ChapterImportItem,
    ): ImportResult {
        item.adoptionJobId?.let { interrupted ->
            adoption.reconcile(interrupted)?.let { return ImportResult(ImportOutcome.IMPORTED, null, it.id) }
        }
        val assignment = item.assignment ?: return ImportResult(ImportOutcome.FAILED, PENDING)
        val entry =
            library.entryById(assignment.libraryId) ?: return ImportResult(ImportOutcome.FAILED, ChapterImportFailure.WORK_NOT_IN_LIBRARY)
        val local = assignment.local
        val chapter =
            if (local != null) {
                // The source may have listed the chapter since the review: it then takes the import, as a merge would.
                val number = ChapterNumber.recognize(local.number, local.name, entry.snapshot.details.manga.recognizedTitle)
                ChapterImportBusinessService.matchChapter(entry, number)
                    ?: ChapterImportBusinessService.localChapter(
                        entry,
                        local,
                        ChapterImportBusinessService.LOCAL_PREFIX + newId(),
                        ChapterListBusinessService.randomKey(),
                        now(),
                        zone,
                    )
            } else {
                assignment.chapterId?.let(entry::chapter)
                    ?: return ImportResult(ImportOutcome.FAILED, ChapterImportFailure.CHAPTER_NOT_IN_LIST)
            }
        val downloadId = newId()
        // Recorded before promotion, so a crash in between is reconciled instead of leaving an output without a record.
        store.updateItems(listOf(item.copy(adoptionJobId = downloadId)))
        val outcome =
            try {
                adoption.adopt(
                    entry,
                    chapter,
                    session.id,
                    StagedImportItem(item.path, item.kind, item.bytes),
                    downloadId,
                    session.replaceExisting,
                )
            } catch (failure: Exception) {
                failed(session.id, failure)
                AdoptionOutcome.Failed(IMPORT_FAILED)
            }
        return when (outcome) {
            is AdoptionOutcome.Imported -> {
                ImportResult(
                    ImportOutcome.IMPORTED,
                    if (outcome.replaced.isEmpty()) null else REPLACED,
                    outcome.downloaded.id,
                )
            }

            is AdoptionOutcome.Skipped -> {
                ImportResult(ImportOutcome.SKIPPED, outcome.reason)
            }

            is AdoptionOutcome.Failed -> {
                ImportResult(ImportOutcome.FAILED, outcome.reason)
            }
        }
    }

    private fun review(
        owner: String,
        id: String,
        change: (List<ChapterImportItem>) -> List<ChapterImportItem>,
    ): ImportSessionView =
        locked(id) {
            val session = owned(owner, id)
            if (session.state != ImportSessionState.REVIEW) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
            store.updateItems(change(store.items(id)))
            view(save(touched(session)))
        }

    private fun selected(
        items: List<ChapterImportItem>,
        itemIds: List<String>,
        valid: Boolean,
    ): List<ChapterImportItem> {
        if (itemIds.isEmpty()) throw ChapterImportFailure(ChapterImportFailure.ITEM_NOT_FOUND)
        val byId = items.associateBy { it.id }
        return itemIds.distinct().map { itemId ->
            val item = byId[itemId] ?: throw ChapterImportFailure(ChapterImportFailure.ITEM_NOT_FOUND)
            if (valid && !item.valid) throw ChapterImportFailure(ChapterImportFailure.ITEM_INVALID)
            item
        }
    }

    private fun view(session: ChapterImportSession): ImportSessionView {
        val items = store.items(session.id)
        val entries = mutableMapOf<String, LibraryEntry?>()

        fun entry(libraryId: String) = entries.getOrPut(libraryId) { library.entryById(libraryId) }
        val works =
            items
                .flatMap { listOfNotNull(it.assignment?.libraryId, it.suggestedLibraryId) }
                .distinct()
                .mapNotNull { libraryId -> entry(libraryId)?.let { libraryId to it.snapshot.details.manga.title } }
                .toMap()
        val chapters =
            items
                .mapNotNull { item ->
                    val assignment = item.assignment ?: return@mapNotNull null
                    val chapterId = assignment.chapterId ?: return@mapNotNull null
                    val work = entry(assignment.libraryId) ?: return@mapNotNull null
                    work.chapter(chapterId) ?: return@mapNotNull null
                    item.id to workChapter(work, chapterId, validate = session.state == ImportSessionState.REVIEW)
                }.toMap()
        val numbers =
            items.associate { item ->
                val title =
                    (item.assignment?.libraryId ?: item.suggestedLibraryId)
                        ?.let(::entry)
                        ?.let { ChapterImportBusinessService.titleIn(item, it) }
                item.id to ChapterImportBusinessService.number(item, title)?.text
            }
        val queue = if (session.state.queued || session.state == ImportSessionState.REVIEW) orderedQueue() else emptyList()
        val places = queue.mapIndexed { index, queued -> queued.id to index + 1 }.toMap()
        return ImportSessionView(
            session,
            items,
            ChapterImportBusinessService.conflicts(items),
            if (session.state == ImportSessionState.REVIEW) ChapterImportBusinessService.blockers(items) else emptySet(),
            works,
            chapters,
            numbers,
            limits(),
            usernames(session.ownerId),
            applying == session.id && session.state.queued,
            places[session.id],
            if (session.state == ImportSessionState.REVIEW) elsewhere(session, items, queue, places) else emptyMap(),
            retryable(session) && items.any { it.result?.outcome == ImportOutcome.FAILED },
        )
    }

    /**
     * The other imports of the queue that import the listed chapter of each marked item of [session],
     * with the owner and the place of each; local chapters only get an ID when they are applied.
     */
    private fun elsewhere(
        session: ChapterImportSession,
        items: List<ChapterImportItem>,
        queue: List<ChapterImportSession>,
        places: Map<String, Int>,
    ): Map<String, List<ImportElsewhere>> {
        val candidates = items.filter { it.valid && it.marked && it.assignment?.chapterId != null && it.assignment?.local == null }
        if (candidates.isEmpty() || queue.isEmpty()) return emptyMap()
        val queued = store.queuedChapters(candidates.mapTo(mutableSetOf()) { checkNotNull(it.assignment).libraryId }, session.id)
        if (queued.isEmpty()) return emptyMap()
        val owners = queue.associate { it.id to it.ownerId }
        val names = mutableMapOf<String, String?>()
        return candidates
            .mapNotNull { item ->
                val assignment = checkNotNull(item.assignment)
                val found =
                    queued
                        .filter { it.libraryId == assignment.libraryId && it.chapterId == assignment.chapterId }
                        .map { it.sessionId }
                        .distinct()
                        .mapNotNull { other ->
                            val place = places[other] ?: return@mapNotNull null
                            val owner = owners.getValue(other)
                            ImportElsewhere(other, names.getOrPut(owner) { usernames(owner) }, place)
                        }.sortedBy { it.position }
                if (found.isEmpty()) null else item.id to found
            }.toMap()
    }

    /** The queue in the order it is applied: the import being applied first, then the others by position. */
    private fun orderedQueue(): List<ChapterImportSession> =
        store.queue().sortedBy {
            if (it.state ==
                ImportSessionState.APPLYING
            ) {
                0
            } else {
                1
            }
        }

    /** [sessions] as the lists show them, with their counts, the titles of their works and their owners. */
    private fun batches(sessions: List<ChapterImportSession>): List<ImportBatchView> {
        if (sessions.isEmpty()) return emptyList()
        val counts = store.counts(sessions.map { it.id })
        val titles = mutableMapOf<String, String?>()
        val names = mutableMapOf<String, String?>()
        return sessions.map { session ->
            val count = counts[session.id] ?: ImportItemCounts()
            ImportBatchView(
                session,
                names.getOrPut(session.ownerId) { usernames(session.ownerId) },
                count,
                count.libraryIds
                    .mapNotNull { libraryId -> titles.getOrPut(libraryId) { library.entryById(libraryId)?.title() } }
                    .sortedWith(String.CASE_INSENSITIVE_ORDER),
                applying == session.id && session.state.queued,
                retryable(session) && (count.outcomes[ImportOutcome.FAILED] ?: 0) > 0,
            )
        }
    }

    private fun workChapter(
        entry: LibraryEntry,
        chapterId: String,
        validate: Boolean,
    ): ImportWorkChapter {
        val chapter = checkNotNull(entry.chapter(chapterId))
        val downloads = adoption.sameChapter(entry, chapter).filter { it.chapterId == chapterId }
        val downloaded = if (validate) downloads.any { reader.images(it) != null } else downloads.isNotEmpty()
        return ImportWorkChapter(
            chapter.id,
            chapter.chapter.name,
            chapter.chapter.number,
            ChapterNumber.of(chapter.chapter)?.text,
            downloaded,
            chapter.superseded,
            chapter.local,
        )
    }

    private fun owned(
        owner: String,
        id: String,
    ): ChapterImportSession {
        val session = store.session(id)
        // Another user's session is not found, never forbidden, so its existence does not leak.
        if (session == null || session.ownerId != owner || session.state == ImportSessionState.DISCARDED) {
            throw ChapterImportFailure(ChapterImportFailure.SESSION_NOT_FOUND)
        }
        return session
    }

    /** A session [user] may see: their own draft, or any import of the queue or the history. */
    private fun visible(
        user: String,
        id: String,
    ): ChapterImportSession {
        val session = store.session(id)
        // Another user's draft is not found, never forbidden, so its existence does not leak.
        if (session == null || session.state == ImportSessionState.DISCARDED || (session.state.draft && session.ownerId != user)) {
            throw ChapterImportFailure(ChapterImportFailure.SESSION_NOT_FOUND)
        }
        return session
    }

    /**
     * Changes an import of the queue or the history under its lock, reading it again when another
     * change came first; [change] throws to refuse, or returns null to leave it as it is.
     */
    private fun transition(
        id: String,
        change: (ChapterImportSession) -> ChapterImportSession?,
    ): ChapterImportSession {
        repeat(RETRIES) {
            val saved =
                locked(id) {
                    val session = store.session(id)
                    if (session == null || session.state.draft || session.state == ImportSessionState.DISCARDED) {
                        throw ChapterImportFailure(ChapterImportFailure.SESSION_NOT_FOUND)
                    }
                    val next = change(session)
                    when {
                        next == null -> session
                        store.update(next) -> next.copy(revision = next.revision + 1)
                        else -> null
                    }
                }
            if (saved != null) return saved
        }
        throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
    }

    private fun discardNow(session: ChapterImportSession) {
        storage { files.discard(session.id) }
        store.discard(session.id, now())
    }

    private fun touched(session: ChapterImportSession): ChapterImportSession {
        val time = now()
        return session.copy(updatedAt = time, expiresAt = time + defaults.expiryMillis)
    }

    private fun save(session: ChapterImportSession): ChapterImportSession {
        if (!store.update(session)) throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
        return session.copy(revision = session.revision + 1)
    }

    private fun <T> storage(action: () -> T): T =
        try {
            action()
        } catch (failure: FileFailure) {
            throw ChapterImportFailure(ChapterImportFailure.STORAGE_UNAVAILABLE).apply { initCause(failure) }
        } catch (failure: IOException) {
            throw ChapterImportFailure(ChapterImportFailure.STORAGE_UNAVAILABLE).apply { initCause(failure) }
        } catch (failure: UncheckedIOException) {
            throw ChapterImportFailure(ChapterImportFailure.STORAGE_UNAVAILABLE).apply { initCause(failure) }
        }

    private fun <T> locked(
        key: String,
        action: () -> T,
    ): T = synchronized(locks.computeIfAbsent(key) { Any() }) { action() }

    companion object {
        const val NOT_SELECTED = "NOT_SELECTED"
        const val PENDING = "PENDING"
        const val REPLACED = "REPLACED"
        const val IMPORT_FAILED = "IMPORT_FAILED"
        const val CANCELLED = "CANCELLED"
        private const val RETRIES = 5
        private const val MAX_PAGE_SIZE = 100

        private fun singleThread(name: String): ExecutorService =
            Executors.newSingleThreadExecutor { Thread(it, name).apply { isDaemon = true } }
    }
}
