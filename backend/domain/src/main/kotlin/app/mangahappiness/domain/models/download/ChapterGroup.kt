package app.mangahappiness.domain.models.download

import app.mangahappiness.domain.models.progress.ChapterIdentity

/** The chapter a group of jobs belongs to: a chapter key, or a source identity without one. */
sealed interface ChapterGroup {
    data class Keyed(
        val key: String,
    ) : ChapterGroup

    data class Unkeyed(
        val identity: ChapterIdentity,
    ) : ChapterGroup
}
