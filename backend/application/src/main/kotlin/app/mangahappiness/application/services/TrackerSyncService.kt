package app.mangahappiness.application.services

import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.PendingTrackerOperation
import app.mangahappiness.application.models.TrackerSyncReason
import app.mangahappiness.application.models.TrackerSyncResult
import app.mangahappiness.application.models.TrackerWork
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.application.stores.TrackerLinkStore
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.tracker.TrackerConnection
import app.mangahappiness.domain.models.tracker.TrackerEntry
import app.mangahappiness.domain.models.tracker.TrackerLink
import app.mangahappiness.domain.models.tracker.TrackerRuleViolation
import app.mangahappiness.domain.models.tracker.TrackerWorkKey
import app.mangahappiness.domain.services.ReadingProgressBusinessService
import app.mangahappiness.domain.services.TrackerSyncBusinessService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Work links and progress synchronization of the signed-in user. Local progress is always
 * committed before any provider call and SQLite transactions never span HTTP. Completing a linked
 * chapter in the reader queues a send for each connection with "send after reading"; the user's
 * manual actions (read and unread marks, an edited list entry) take priority and reach every linked
 * connection whatever its triggers. Opening a linked library work, or linking it, synchronizes each
 * connection with "synchronize on open" both ways. Automatic exchanges never lower a counter; only
 * manual actions do. Connections are isolated: one failing never stops another. Every change of a
 * read counter, here or at the provider, is logged with the work, the chapters and the reason.
 */
class TrackerSyncService(
    private val trackers: TrackerService,
    private val links: TrackerLinkStore,
    private val progress: ReadingProgressService,
    private val progressStore: ReadingProgressStore,
    private val library: LibraryRepository,
    private val now: () -> Long = System::currentTimeMillis,
    private val maxAttempts: Int = 5,
    private val retryBaseMillis: Long = 30_000,
    /** Chapters marked read locally: by a manual counter, or imported from a tracker (true). */
    private val markedRead: (String, List<ChapterIdentity>, Boolean) -> Unit = { _, _, _ -> },
    private val log: WorkLog = WorkLog.NONE,
    /** The username of a user's public id, so logs name whose progress changed. */
    private val username: (String) -> String? = { null },
) {
    class LinkedWork(
        val link: TrackerLink,
        val account: TrackerConnection,
    )

    fun links(
        userId: String,
        sourceId: String,
        mangaId: String,
    ): List<LinkedWork> {
        val connections = trackers.connections(userId).associateBy { it.id }
        return links.links(userId, key(sourceId, mangaId)).mapNotNull { link ->
            connections[link.connectionId]?.let { LinkedWork(link, it) }
        }
    }

    /**
     * Links the work to the chosen result; only an explicit choice creates or replaces a link. A
     * library work whose connection synchronizes on open is synchronized right away, as if opened.
     */
    fun link(
        userId: String,
        sourceId: String,
        mangaId: String,
        connectionId: String,
        remote: TrackerWork,
    ): LinkedWork {
        val connection = trackers.stored(userId, connectionId).info
        if (remote.remoteId.isBlank() || remote.remoteId.length > MAX_ID || remote.title.isBlank() || remote.title.length > MAX_TITLE) {
            throw TrackerRuleViolation(TrackerRuleViolation.INVALID_LINK)
        }
        val url = remote.url?.takeIf { it.length <= MAX_URL && (it.startsWith("https://") || it.startsWith("http://")) }
        val work = key(sourceId, mangaId)
        val saved = links.save(userId, connectionId, work, remote.copy(url = url))
        if (work !is TrackerWorkKey.Library || !connection.syncOnOpen) return LinkedWork(saved, connection)
        synchronize(userId, sourceId, mangaId, LinkedWork(saved, connection))
        return links(userId, sourceId, mangaId).firstOrNull { it.account.id == connectionId } ?: LinkedWork(saved, connection)
    }

    fun unlink(
        userId: String,
        sourceId: String,
        mangaId: String,
        connectionId: String,
    ) {
        trackers.stored(userId, connectionId)
        if (!links.delete(userId, connectionId, key(sourceId, mangaId))) throw TrackerRuleViolation(TrackerRuleViolation.LINK_NOT_FOUND)
    }

    /**
     * After a committed completion: queues the eligible counter for every linked connection that
     * sends after reading, only among [connections] (ids) when given, as an OPDS key chooses. Delivery
     * happens later, so the reader never waits for a provider.
     */
    fun chapterCompleted(
        userId: String,
        chapter: ChapterIdentity,
        connections: Set<String>? = null,
    ) {
        val linked = links(userId, chapter.sourceId, chapter.mangaId).filter { connections == null || it.account.id in connections }
        raise(userId, chapter.sourceId, chapter.mangaId, linked, manual = false)
    }

    /**
     * After a committed manual mark, for every linked connection whatever its triggers: a read mark
     * queues a raise like a completion. An unread mark lowers only a counter whose last chapter is
     * the one unmarked (unread 188 at 188 sends 187); a counter beyond it stays, and synchronizing on
     * open will mark the chapter read again.
     */
    fun chapterMarked(
        userId: String,
        chapter: ChapterIdentity,
        read: Boolean,
    ) {
        val linked = links(userId, chapter.sourceId, chapter.mangaId)
        if (read) return raise(userId, chapter.sourceId, chapter.mangaId, linked, manual = true)
        if (linked.isEmpty()) return
        val chapters = progress.chapters(MangaIdentity(chapter.sourceId, chapter.mangaId))
        val listed = chapters.firstOrNull { ReadingProgressBusinessService.identity(it) == chapter } ?: return
        val counter = TrackerSyncBusinessService.counterOf(chapters, listed) ?: return
        linked.forEach { links.enqueue(it.link.id, it.link.revision, counter - 1, now(), cap = true, bound = counter, manual = true) }
    }

    private fun raise(
        userId: String,
        sourceId: String,
        mangaId: String,
        candidates: List<LinkedWork>,
        manual: Boolean,
    ) {
        val linked = if (manual) candidates else candidates.filter { it.account.sendOnRead }
        if (linked.isEmpty()) return
        val local = plan(userId, sourceId, mangaId, Int.MAX_VALUE).local
        if (local <= 0) return
        linked.forEach { links.enqueue(it.link.id, it.link.revision, local, now(), manual = manual) }
    }

    /**
     * Opening a linked work of the library: each connection with "synchronize on open" reads the
     * remote counter and the side that is behind moves forward. Returns one result per connection.
     */
    fun synchronize(
        userId: String,
        sourceId: String,
        mangaId: String,
    ): List<TrackerSyncResult> {
        if (key(sourceId, mangaId) !is TrackerWorkKey.Library) throw TrackerRuleViolation(TrackerRuleViolation.NOT_IN_LIBRARY)
        val linked = links(userId, sourceId, mangaId).filter { it.account.syncOnOpen }
        if (linked.isEmpty()) return emptyList()
        val pool = Executors.newVirtualThreadPerTaskExecutor()
        try {
            return linked
                .map { item -> pool.submit<TrackerSyncResult> { synchronize(userId, sourceId, mangaId, item) } }
                .map { future ->
                    runCatching { future.get(SYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS) }.getOrElse {
                        future.cancel(true)
                        null
                    }
                }.zip(linked) { result, item ->
                    result ?: TrackerSyncResult(item.account.id, TrackerSyncResult.FAILED, error = TrackerFailure.UNAVAILABLE)
                }
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * The linked work in the account's list, read from the provider, or null when it is not in the
     * list. A send still waiting for the link (a mark made moments ago) is delivered first, so the
     * entry shows it; one waiting to be retried keeps its schedule.
     */
    fun entry(
        userId: String,
        sourceId: String,
        mangaId: String,
        connectionId: String,
    ): TrackerEntry? {
        val link = linked(userId, sourceId, mangaId, connectionId)
        links.pendingOperation(link.id)?.takeIf { it.attempts == 0 }?.let(::deliver)
        return trackers.withCredentials(trackers.stored(userId, connectionId)) { provider, credentials ->
            provider.entry(credentials, link.remoteId).also { links.recordSync(link.id, it?.chaptersRead, null) }
        }
    }

    /**
     * Saves the user's manual edit of the linked work in the account's list. It may lower the
     * counter, and a send still waiting for the link is dropped so it never overwrites the edit.
     * Being manual, the saved counter also applies locally: numbered chapters up to it become read
     * and those after it unread (nothing changes with a numbering restart), and the other linked
     * connections follow whatever their triggers.
     */
    fun saveEntry(
        userId: String,
        sourceId: String,
        mangaId: String,
        connectionId: String,
        entry: TrackerEntry,
    ): TrackerEntry {
        val link = linked(userId, sourceId, mangaId, connectionId)
        links.dropOperation(link.id)
        val stored = trackers.stored(userId, connectionId)
        val saved =
            trackers.withCredentials(stored) { provider, credentials ->
                provider.saveEntry(credentials, link.remoteId, entry).also { links.recordSync(link.id, it.chaptersRead, null) }
            }
        if (saved.chaptersRead != link.remoteProgress) {
            logSent(userId, stored.info.provider, link.work, link.remoteProgress, saved.chaptersRead, TrackerSyncReason.MANUAL_EDIT)
        }
        val plan =
            TrackerSyncBusinessService.manual(
                progress.chapters(MangaIdentity(sourceId, mangaId)),
                progressStore.work(userId, sourceId, mangaId).associateBy { it.chapter },
                saved.chaptersRead,
            ) ?: return saved
        val read = progressStore.markRead(userId, plan.markRead)
        if (read.isNotEmpty()) runCatching { markedRead(userId, read.map { it.chapter }, false) }
        val unread = progressStore.markUnread(userId, plan.markUnread)
        logLocal(userId, stored.info.provider, link.work, read.map { it.chapter }, "read", TrackerSyncReason.MANUAL_EDIT)
        logLocal(userId, stored.info.provider, link.work, unread.map { it.chapter }, "unread", TrackerSyncReason.MANUAL_EDIT)
        val others = links(userId, sourceId, mangaId).filter { it.account.id != connectionId }
        if (unread.isNotEmpty()) {
            others.forEach { links.enqueue(it.link.id, it.link.revision, saved.chaptersRead, now(), cap = true, manual = true) }
        }
        if (read.isNotEmpty()) raise(userId, sourceId, mangaId, others, manual = true)
        return saved
    }

    /**
     * The counter local reading would give the work: the last number of the leading run of read
     * chapters, as synchronization compares it. Zero with a numbering restart or nothing read.
     */
    fun localChapters(
        userId: String,
        sourceId: String,
        mangaId: String,
    ): Int = plan(userId, sourceId, mangaId, Int.MAX_VALUE).takeUnless { it.ambiguous }?.local ?: 0

    private fun linked(
        userId: String,
        sourceId: String,
        mangaId: String,
        connectionId: String,
    ): TrackerLink =
        links(userId, sourceId, mangaId).firstOrNull { it.account.id == connectionId }?.link
            ?: throw TrackerRuleViolation(TrackerRuleViolation.LINK_NOT_FOUND)

    /** Delivers due sends, each checked against its link and trigger first. */
    fun tick() {
        links.dueOperations(now(), BATCH).forEach(::deliver)
    }

    private fun synchronize(
        userId: String,
        sourceId: String,
        mangaId: String,
        item: LinkedWork,
    ): TrackerSyncResult =
        try {
            synchronizeLinked(userId, sourceId, mangaId, item, TrackerSyncReason.SYNC_ON_OPEN)
        } catch (failure: TrackerFailure) {
            TrackerSyncResult(item.account.id, TrackerSyncResult.FAILED, error = failure.code)
        } catch (failure: TrackerRuleViolation) {
            TrackerSyncResult(item.account.id, TrackerSyncResult.FAILED, error = failure.code)
        }

    /**
     * Synchronizes one linked library work both ways, as opening it does: the side that is behind
     * moves forward. A provider failure is recorded on the link and thrown, so a caller going through
     * many works decides whether to go on. [reason] is what the logs of a change name.
     */
    fun synchronizeLinked(
        userId: String,
        sourceId: String,
        mangaId: String,
        item: LinkedWork,
        reason: TrackerSyncReason,
    ): TrackerSyncResult {
        val connectionId = item.account.id
        return try {
            val stored = trackers.stored(userId, connectionId)
            trackers.withCredentials(stored) { provider, credentials ->
                val remote = provider.progress(credentials, item.link.remoteId)?.chaptersRead ?: 0
                val plan = plan(userId, sourceId, mangaId, remote)
                val send = plan.send
                when {
                    plan.ambiguous -> {
                        links.recordSync(item.link.id, remote, null)
                        TrackerSyncResult(connectionId, TrackerSyncResult.AMBIGUOUS, remote)
                    }

                    send != null -> {
                        val saved = provider.updateProgress(credentials, item.link.remoteId, send)
                        links.recordSync(item.link.id, saved.chaptersRead, null)
                        logSent(userId, item.account.provider, item.link.work, remote, saved.chaptersRead, reason)
                        TrackerSyncResult(connectionId, TrackerSyncResult.SENT, saved.chaptersRead)
                    }

                    plan.markRead.isNotEmpty() -> {
                        val changed = progressStore.markRead(userId, plan.markRead)
                        if (changed.isNotEmpty()) runCatching { markedRead(userId, changed.map { it.chapter }, true) }
                        logLocal(userId, item.account.provider, item.link.work, changed.map { it.chapter }, "read", reason, remote)
                        links.recordSync(item.link.id, remote, null)
                        TrackerSyncResult(connectionId, TrackerSyncResult.IMPORTED, remote, changed.size)
                    }

                    else -> {
                        links.recordSync(item.link.id, remote, null)
                        TrackerSyncResult(connectionId, TrackerSyncResult.UNCHANGED, remote)
                    }
                }
            }
        } catch (failure: TrackerFailure) {
            runCatching { links.recordSync(item.link.id, item.link.remoteProgress, failure.code) }
            throw failure
        }
    }

    private fun deliver(operation: PendingTrackerOperation) {
        // A replaced or removed link, a changed account or, for a send that is not manual, a disabled
        // trigger drops the send.
        if (links.linkRevision(operation.linkId) != operation.linkRevision) return links.finishOperation(operation.id)
        val stored =
            runCatching { trackers.stored(operation.userId, operation.connectionId) }.getOrNull()
                ?: return links.finishOperation(operation.id)
        if (!operation.manual && !stored.info.sendOnRead) return links.finishOperation(operation.id)
        try {
            trackers.withCredentials(stored) { provider, credentials ->
                val remote = provider.progress(credentials, operation.remoteId)?.chaptersRead ?: 0
                val reached =
                    if (applies(operation, remote)) {
                        provider.updateProgress(credentials, operation.remoteId, operation.targetChapters).chaptersRead.also {
                            val reason = if (operation.manual) TrackerSyncReason.MANUAL_MARK else TrackerSyncReason.CHAPTER_READ
                            logSent(operation.userId, stored.info.provider, operation.work, remote, it, reason)
                        }
                    } else {
                        remote
                    }
                links.recordSync(operation.linkId, reached, null)
            }
            links.finishOperation(operation.id)
        } catch (failure: TrackerFailure) {
            val attempts = operation.attempts + 1
            if (failure.retryable && attempts < maxAttempts) {
                val wait = failure.retryAfterSeconds?.times(1000) ?: (retryBaseMillis shl (attempts - 1))
                links.retryOperation(operation.id, attempts, now() + wait, failure.code)
            } else {
                links.recordSync(operation.linkId, null, failure.code)
                links.finishOperation(operation.id)
            }
        }
    }

    private fun applies(
        operation: PendingTrackerOperation,
        remote: Int,
    ): Boolean =
        if (operation.cap) {
            remote > operation.targetChapters && (operation.bound == null || remote <= operation.bound)
        } else {
            operation.targetChapters > remote
        }

    private fun plan(
        userId: String,
        sourceId: String,
        mangaId: String,
        remote: Int,
    ) = TrackerSyncBusinessService.aggregate(
        progress.chapters(MangaIdentity(sourceId, mangaId)),
        progressStore.work(userId, sourceId, mangaId).associateBy { it.chapter },
        remote,
    )

    /** Logs a counter the provider now keeps for the work: its chapter, the one before and why. */
    private fun logSent(
        userId: String,
        provider: String,
        work: TrackerWorkKey,
        previous: Int?,
        chapter: Int,
        reason: TrackerSyncReason,
    ) = runCatching {
        log.info(
            "Tracker progress updated at the provider reason=${reason.wire} provider=$provider ${describe(work)} " +
                "chapter=$chapter previous=${previous ?: "unknown"} ${who(userId)}",
        )
    }

    /**
     * Logs chapters whose read state changed here because of a tracker: which ones, by number, and
     * why. [remote] is the provider's counter they followed, when one did.
     */
    private fun logLocal(
        userId: String,
        provider: String,
        work: TrackerWorkKey,
        chapters: List<ChapterIdentity>,
        state: String,
        reason: TrackerSyncReason,
        remote: Int? = null,
    ) = runCatching {
        if (chapters.isEmpty()) return@runCatching
        val first = chapters.first()
        val numbers =
            progress
                .chapters(MangaIdentity(first.sourceId, first.mangaId))
                .associate { ReadingProgressBusinessService.identity(it) to it }
        val named =
            chapters.map { identity ->
                numbers[identity]?.let(ReadingProgressBusinessService::number)?.stripTrailingZeros()?.toPlainString() ?: identity.chapterId
            }
        val shown =
            if (named.size >
                MAX_LOGGED_CHAPTERS
            ) {
                named.take(MAX_LOGGED_CHAPTERS) + "+${named.size - MAX_LOGGED_CHAPTERS} more"
            } else {
                named
            }
        log.info(
            "Tracker progress applied locally reason=${reason.wire} provider=$provider ${describe(work)} state=$state " +
                "count=${chapters.size} chapters=${shown.joinToString(",")}" + (remote?.let { " remote=$it" } ?: "") + " ${who(userId)}",
        )
    }

    /** The user as the logs name them: reading progress belongs to each user. */
    fun who(userId: String): String = "user=${runCatching { username(userId) }.getOrNull() ?: "unknown"} userId=$userId"

    /** The work as the logs name it: its library title and id, or its source and work ids. */
    private fun describe(work: TrackerWorkKey): String =
        when (work) {
            is TrackerWorkKey.Library -> {
                val title =
                    library
                        .entryById(work.libraryId)
                        ?.snapshot
                        ?.details
                        ?.manga
                        ?.title
                "work=\"${title?.replace('"', '\'')?.take(MAX_LOGGED_TITLE) ?: "unknown"}\" library=${work.libraryId}"
            }

            is TrackerWorkKey.Source -> {
                "source=${work.sourceId} manga=${work.mangaId}"
            }
        }

    /** The library entry bound to the work, or that once held it (detached or migrated), else the source key. */
    fun key(
        sourceId: String,
        mangaId: String,
    ): TrackerWorkKey {
        if (sourceId.isBlank() || mangaId.isBlank()) throw TrackerRuleViolation(TrackerRuleViolation.INVALID_WORK)
        val entry = library.entry(MangaIdentity(sourceId, mangaId)) ?: library.resolve(sourceId, mangaId)
        return entry?.let { TrackerWorkKey.Library(it.libraryId) } ?: TrackerWorkKey.Source(sourceId, mangaId)
    }

    private companion object {
        const val BATCH = 20
        const val MAX_ID = 256
        const val MAX_TITLE = 1024
        const val MAX_URL = 2048
        const val SYNC_TIMEOUT_SECONDS = 45L
        const val MAX_LOGGED_CHAPTERS = 20
        const val MAX_LOGGED_TITLE = 200
    }
}
