package app.mangahappiness.application.models

import app.mangahappiness.domain.models.download.DownloadCandidate
import app.mangahappiness.domain.models.download.DownloadedChapter

/**
 * The copies of one chapter waiting for the reconciliation: its [candidates], newest first, among
 * them the downloaded chapter now in its place ([current]) as a candidate whose output path is its
 * relative path.
 */
data class DownloadCandidateGroup(
    val current: DownloadedChapter?,
    val candidates: List<DownloadCandidate>,
)
