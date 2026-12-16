package app.mangahappiness.application.services

import app.mangahappiness.application.ChapterImportFailure
import app.mangahappiness.application.ChapterImportFiles
import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.AdoptionOutcome
import app.mangahappiness.application.models.ImportLimits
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
import java.util.concurrent.TimeUnit

/**
 * The chapter import of curators and administrators: a durable session per user that receives
 * files, analyzes them into items, lets the user review the work and chapter of each item and
 * applies the marked ones through [ChapterAdoptionService], ending with a report. Analysis and
 * confirmation run in one background worker; a session interrupted in either step continues after
 * [recover]. Every change is checked against the session state and owner, and runs under a lock per
 * session so concurrent requests never interleave.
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
    private val worker: ExecutorService =
        Executors.newSingleThreadExecutor {
            Thread(
                it,
                "manga-chapter-import",
            ).apply { isDaemon = true }
        },
    private val failed: (sessionId: String, failure: Exception) -> Unit = { _, _ -> },
    private val settings: ChapterImportSettingsStore? = null,
    /** The zone of the import day a local chapter is released on. */
    private val zone: ZoneId = ZoneId.systemDefault(),
) : AutoCloseable {
    private val locks = ConcurrentHashMap<String, Any>()

    private fun LibraryEntry.title(): String = snapshot.details.manga.title

    /** The published limits: the upload limits administrators configured, the item count and expiry. */
    fun limits(): ImportLimits {
        val configured = settings?.importSettings() ?: return defaults
        return defaults.copy(
            maxFileBytes = configured.maxFileBytes,
            maxSessionBytes = configured.maxSessionBytes,
            maxFiles = configured.maxFiles,
        )
    }

    fun importSettings(): ImportSettings =
        settings?.importSettings() ?: ImportSettings(defaults.maxFileBytes, defaults.maxSessionBytes, defaults.maxFiles)

    /** Saves new upload limits; uploads already stored are kept. Fails with `INVALID_IMPORT_SETTINGS` when they are out of range. */
    fun saveImportSettings(
        maxFileBytes: Long,
        maxSessionBytes: Long,
        maxFiles: Int,
    ): ImportSettings {
        val store = checkNotNull(settings) { "Import settings are not stored" }
        val value =
            try {
                ImportSettings(maxFileBytes, maxSessionBytes, maxFiles)
            } catch (_: IllegalArgumentException) {
                throw ChapterImportFailure(ChapterImportFailure.INVALID_SETTINGS)
            }
        store.saveImportSettings(value)
        return value
    }

    /** The caller's newest session that was not discarded, in the step where it stopped. */
    fun current(owner: String): ImportSessionView? = store.latest(owner)?.let(::view)

    /**
     * Starts a new session. A reported session of the caller is discarded first; an open one fails
     * with `IMPORT_SESSION_ACTIVE`, since one curator works on one import at a time.
     */
    fun start(owner: String): ImportSessionView =
        locked("owner:$owner") {
            store.latest(owner)?.let { latest ->
                if (latest.state.open) throw ChapterImportFailure(ChapterImportFailure.SESSION_ACTIVE)
                discardNow(latest)
            }
            val time = now()
            val session =
                ChapterImportSession(
                    newId(),
                    owner,
                    ImportSessionState.UPLOADING,
                    createdAt = time,
                    updatedAt = time,
                    expiresAt =
                        time + defaults.expiryMillis,
                )
            store.create(session)
            view(session)
        }

    fun session(
        owner: String,
        id: String,
    ): ImportSessionView = view(owned(owner, id))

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
        val maximum = minOf(limits.maxFileBytes, remaining)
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
            worker.execute { analysis(id) }
            view(analyzing)
        }

    /** The library works items can be assigned to, by title. */
    fun works(): List<ImportWork> =
        library
            .library()
            .map { ImportWork(it.libraryId, it.snapshot.details.manga.title, it.canonicalSourceId, WorkNsfwBusinessService.effective(it)) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })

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
     * Applies the marked items in the background with the session's replacement option; refused with
     * `IMPORT_NOT_CONFIRMABLE` while an item is pending, two items conflict or nothing is marked.
     */
    fun confirm(
        owner: String,
        id: String,
        replace: Boolean,
    ): ImportSessionView =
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
            val applying = save(touched(session).copy(state = ImportSessionState.APPLYING, replaceExisting = replace))
            worker.execute { application(id) }
            view(applying)
        }

    /** Discards a session that is not analyzing or applying: its files are deleted and no download is created. */
    fun discard(
        owner: String,
        id: String,
    ) {
        locked(id) {
            val session = owned(owner, id)
            if (session.state == ImportSessionState.ANALYZING || session.state == ImportSessionState.APPLYING) {
                throw ChapterImportFailure(ChapterImportFailure.INVALID_STATE)
            }
            discardNow(session)
        }
    }

    /**
     * Discards sessions without activity past their expiry (not while analyzing or applying) and
     * deletes session folders no open session keeps. Returns how many sessions expired.
     */
    fun expire(): Int {
        var expired = 0
        val time = now()
        for (session in store.sessions()) {
            if (session.expiresAt > time || session.state == ImportSessionState.ANALYZING ||
                session.state == ImportSessionState.APPLYING
            ) {
                continue
            }
            locked(session.id) {
                val current = store.session(session.id) ?: return@locked
                if (current.state != ImportSessionState.DISCARDED && current.expiresAt <= now() &&
                    current.state != ImportSessionState.ANALYZING && current.state != ImportSessionState.APPLYING
                ) {
                    discardNow(current)
                    expired++
                }
            }
        }
        val kept = store.sessions().filter { it.state.open }.mapTo(mutableSetOf()) { it.id }
        for (folder in files.sessions()) {
            if (folder !in kept) runCatching { locked(folder) { if (store.session(folder)?.state?.open != true) files.discard(folder) } }
        }
        return expired
    }

    /** Continues the analyses and confirmations a restart interrupted. */
    fun recover() {
        for (session in store.sessions()) {
            when (session.state) {
                ImportSessionState.ANALYZING -> worker.execute { analysis(session.id) }
                ImportSessionState.APPLYING -> worker.execute { application(session.id) }
                else -> Unit
            }
        }
    }

    override fun close() {
        worker.shutdownNow()
        worker.awaitTermination(5, TimeUnit.SECONDS)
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
                val number = ChapterImportBusinessService.number(pending, entry.title())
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

    private fun application(id: String) {
        try {
            val session = store.session(id)?.takeIf { it.state == ImportSessionState.APPLYING } ?: return
            for (item in store.items(id)) {
                if (item.result != null) continue
                val result =
                    when {
                        !item.valid -> ImportResult(ImportOutcome.INVALID, item.invalidReason)
                        !item.marked -> ImportResult(ImportOutcome.SKIPPED, NOT_SELECTED)
                        else -> applied(session, item)
                    }
                store.updateItems(listOf(item.copy(result = result, adoptionJobId = null)))
            }
            runCatching { files.discard(id) }
            locked(id) {
                store
                    .session(
                        id,
                    )?.takeIf { it.state == ImportSessionState.APPLYING }
                    ?.let { save(touched(it).copy(state = ImportSessionState.DONE)) }
            }
        } catch (failure: Exception) {
            // The session stays APPLYING and continues on the next recovery.
            failed(id, failure)
        }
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
                val number = ChapterNumber.recognize(local.number, local.name, entry.title())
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
                        ?.snapshot
                        ?.details
                        ?.manga
                        ?.title
                item.id to ChapterImportBusinessService.number(item, title)?.text
            }
        return ImportSessionView(
            session,
            items,
            ChapterImportBusinessService.conflicts(items),
            if (session.state == ImportSessionState.REVIEW) ChapterImportBusinessService.blockers(items) else emptySet(),
            works,
            chapters,
            numbers,
            limits(),
        )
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
        private const val RETRIES = 3
    }
}
