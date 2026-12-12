package app.mangahappiness.application.models

import app.mangahappiness.domain.models.source.SourceReference

/**
 * What `toLocal` answered for one backup work: a candidate work ID (null when not recognized), its
 * opaque reference when the source gave enough to load its details, and its chapters.
 */
data class LocalWorkCandidate(
    val key: String,
    val mangaId: String?,
    val chapters: List<LocalChapterCandidate>,
    val reference: SourceReference? = null,
    val title: String? = null,
)
