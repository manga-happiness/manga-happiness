package app.mangahappiness.application.services

import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.ChapterVerificationStatus
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.application.stores.DownloadCandidateStore
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.services.DownloadedChapterBusinessService

/**
 * Chooses the downloaded chapter of each chapter that has more than one copy: the outputs migrated
 * from completed jobs and the downloaded chapters a chapter list joined. It runs at startup, before
 * requests are served, and after the commits that create candidates, before the manifest upgrade and
 * the output removals.
 *
 * Each candidate's relative path comes from its place in the output layout, never from the text of
 * the recorded path; a candidate outside the layout is dropped with a warning and its files kept. A
 * chapter with one candidate is registered without reading files. Otherwise the outputs are
 * checked newest first against every SHA-256 of their manifests, as at promotion, outside any
 * transaction: the first one that matches is registered and only the
 * older ones are recorded for removal; newer ones that do not validate stay on disk without a
 * record. Without a valid one the newest is registered and nothing is removed. Each chapter is
 * settled in its own transaction, so an interrupted run resumes where it stopped.
 */
class DownloadCandidateReconciliationService(
    private val candidates: DownloadCandidateStore,
    private val outputs: ChapterOutputReader,
    private val log: WorkLog = WorkLog.NONE,
) {
    /** One pass over every pending chapter; returns how many chapters were settled. */
    @Synchronized
    fun run(): Int {
        if (!candidates.hasCandidates()) return 0
        var settled = 0
        for (group in candidates.groups()) {
            val current = group.current
            val placed =
                group.candidates.mapNotNull { candidate ->
                    val path =
                        if (candidate.chapter.id ==
                            current?.id
                        ) {
                            current.relativePath
                        } else {
                            DownloadedChapterBusinessService.relativePath(candidate)
                        }
                    if (path == null) {
                        log.within(
                            mapOf("download" to candidate.chapter.id),
                        ) { log.warn("Download candidate outside the output layout kept") }
                        candidates.drop(listOf(candidate.chapter.id))
                        null
                    } else {
                        candidate to candidate.chapter.copy(relativePath = path)
                    }
                }
            if (placed.isEmpty()) continue
            val stored = placed.map { it.first }.filter { it.chapter.id != current?.id }.map { it.chapter.id }
            val chosenIndex =
                if (placed.size == 1) {
                    0
                } else {
                    placed.indexOfFirst { (_, chapter) -> outputs.verify(chapter).status == ChapterVerificationStatus.VERIFIED }
                }
            val chosen: DownloadedChapter
            val removed: List<DownloadedChapter>
            if (chosenIndex < 0) {
                chosen = placed.first().second
                removed = emptyList()
                log.within(mapOf("download" to chosen.id)) { log.warn("No copy of a downloaded chapter validates; all are kept") }
            } else {
                chosen = placed[chosenIndex].second
                removed = placed.drop(chosenIndex + 1).map { it.second }
                if (chosenIndex > 0) {
                    log.within(mapOf("download" to chosen.id)) {
                        log.warn("Newer copies of a downloaded chapter do not validate and are kept without a record count=$chosenIndex")
                    }
                }
            }
            if (candidates.settle(stored, current, chosen, removed)) settled++
        }
        return settled
    }
}
