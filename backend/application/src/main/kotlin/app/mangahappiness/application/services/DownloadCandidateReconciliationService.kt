package app.mangahappiness.application.services

import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.CopyState
import app.mangahappiness.application.models.DownloadCandidateGroup
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.application.stores.DownloadCandidateStore
import app.mangahappiness.domain.models.download.ChapterPlace
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.services.DownloadedChapterBusinessService
import java.time.Instant

/**
 * Leaves one downloaded chapter in each place (a number of a work) that has more than one copy: those
 * of an upgrade, of a migrated work and of a chapter list that joined them. At startup, before
 * requests are served, [register] gives a chapter to the places without one, from the records alone;
 * the choice itself runs in the background, with the most recent copy being read meanwhile.
 *
 * Each candidate's relative path comes from its place in the output layout, never from the text of
 * the recorded path; a candidate outside the layout is dropped with a warning and its files kept.
 * Copies are checked against every SHA-256 of their manifests, newest first and outside any
 * transaction: the first intact one stays, or the newest when none is, and all the others are
 * recorded for removal and logged. While the storage cannot be read, or holds no copy at all, nothing
 * is decided and the place is looked at again later. Each place is settled in its own transaction,
 * so an interrupted run resumes where it stopped.
 */
class DownloadCandidateReconciliationService(
    private val candidates: DownloadCandidateStore,
    private val outputs: ChapterOutputReader,
    private val log: WorkLog = WorkLog.NONE,
    private val now: () -> Long = System::currentTimeMillis,
    private val retryMillis: Long = 60_000,
) {
    /** Places the storage did not let settle, with when to try them again. */
    private val waiting = HashMap<ChapterPlace, Long>()

    /**
     * Registers the most recent copy of every place without a downloaded chapter, without reading any
     * file; the other copies stay candidates. Returns how many places got one.
     */
    @Synchronized
    fun register(): Int {
        if (!candidates.hasCandidates()) return 0
        return candidates.groups().filter { it.current == null }.count { group ->
            val newest = copies(group).firstOrNull() ?: return@count false
            candidates.settle(listOf(newest.id), null, newest, emptyList())
        }
    }

    /** One pass over every place with several copies; returns how many were settled. */
    @Synchronized
    fun run(): Int {
        if (!candidates.hasCandidates()) {
            waiting.clear()
            return 0
        }
        return candidates.groups().count(::settle)
    }

    private fun settle(group: DownloadCandidateGroup): Boolean {
        val copies = copies(group)
        if (copies.isEmpty()) return false
        val place = DownloadedChapterBusinessService.place(copies.first())
        if ((waiting[place] ?: 0) > now()) return false
        val chosen = if (copies.size == 1) copies.single() else choose(copies)
        if (chosen == null) {
            if (waiting.put(place, now() + retryMillis) == null) {
                log.within(mapOf("download" to copies.first().id)) {
                    log.warn("The copies of a chapter could not be read; none was deleted ${describe(copies.first())}")
                }
            }
            return false
        }
        waiting.remove(place)
        val removed = copies.filter { it.id != chosen.id }
        val settled = copies.map { it.id }.filter { it != group.current?.id }
        if (!candidates.settle(settled, group.current, chosen, removed)) return false
        for (copy in removed) {
            log.within(mapOf("download" to copy.id)) {
                log.info(
                    "Repeated chapter deleted ${describe(copy)} deleted=${copy.id} of ${Instant.ofEpochMilli(copy.createdAt)} " +
                        "kept=${chosen.id} of ${Instant.ofEpochMilli(chosen.createdAt)}",
                )
            }
        }
        return true
    }

    /** The newest intact copy, or the newest when none is; null when the storage does not tell. */
    private fun choose(copies: List<DownloadedChapter>): DownloadedChapter? {
        var present = false
        for (copy in copies) {
            when (outputs.inspect(copy)) {
                CopyState.INTACT -> {
                    return copy
                }

                CopyState.DAMAGED -> {
                    present = true
                }

                CopyState.MISSING -> {}

                CopyState.UNAVAILABLE -> {
                    return null
                }
            }
        }
        return copies.first().takeIf { present }
    }

    /** The copies of [group] with their relative paths, newest first, dropping those outside the output layout. */
    private fun copies(group: DownloadCandidateGroup): List<DownloadedChapter> =
        group.candidates.mapNotNull { candidate ->
            val id = candidate.chapter.id
            if (id == group.current?.id) return@mapNotNull group.current
            val path = DownloadedChapterBusinessService.relativePath(candidate)
            if (path == null) {
                log.within(mapOf("download" to id)) { log.warn("Download candidate outside the output layout kept") }
                candidates.drop(listOf(id))
                null
            } else {
                candidate.chapter.copy(relativePath = path)
            }
        }

    private fun describe(chapter: DownloadedChapter): String =
        "work=\"${chapter.mangaTitle}\" number=${chapter.chapterNumber ?: "none"} chapter=\"${chapter.chapterName}\""
}
