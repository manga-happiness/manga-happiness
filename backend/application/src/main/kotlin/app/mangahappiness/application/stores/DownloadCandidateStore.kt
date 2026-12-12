package app.mangahappiness.application.stores

import app.mangahappiness.application.models.DownloadCandidateGroup
import app.mangahappiness.domain.models.download.DownloadedChapter

/**
 * Copies of one chapter waiting for the reconciliation: the outputs migrated from completed jobs and
 * the downloaded chapters a chapter list joined with another.
 */
interface DownloadCandidateStore {
    fun hasCandidates(): Boolean

    /** Every candidate, grouped by chapter, with the downloaded chapter now in each place. */
    fun groups(): List<DownloadCandidateGroup>

    /**
     * Settles one group in one transaction: [chosen] (with its relative path) becomes the downloaded
     * chapter of its place, replacing the one there, the outputs in [removed] are recorded for removal
     * and the candidates of [settled] are deleted. False, changing nothing, when the downloaded
     * chapter in the place is no longer [current].
     */
    fun settle(
        settled: List<String>,
        current: DownloadedChapter?,
        chosen: DownloadedChapter,
        removed: List<DownloadedChapter>,
    ): Boolean

    /** Deletes the candidates [ids] without registering or removing anything. */
    fun drop(ids: Collection<String>)
}
