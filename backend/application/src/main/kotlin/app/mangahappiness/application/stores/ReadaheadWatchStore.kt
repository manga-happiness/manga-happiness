package app.mangahappiness.application.stores

import app.mangahappiness.application.models.ReadaheadWatch
import app.mangahappiness.domain.models.progress.ChapterIdentity

interface ReadaheadWatchStore {
    fun open(
        userId: String,
        chapter: ChapterIdentity,
        watch: ReadaheadWatch,
        ttlMillis: Long,
    )

    fun watch(
        userId: String,
        chapter: ChapterIdentity,
    ): ReadaheadWatch?

    /** Claims this opening only if it is current, live, and has not fired. */
    fun claim(
        userId: String,
        chapter: ChapterIdentity,
        watch: ReadaheadWatch,
    ): Boolean
}
