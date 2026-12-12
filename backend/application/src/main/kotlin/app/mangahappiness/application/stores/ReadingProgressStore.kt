package app.mangahappiness.application.stores

import app.mangahappiness.application.models.HistoryRecord
import app.mangahappiness.application.models.ProgressSave
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.progress.ProgressChange

/**
 * Chapter progress of each user, keyed by the user's public id and the chapter identity. Rows go
 * away with their user and never with library membership.
 */
interface ReadingProgressStore {
    /** Every chapter of one work the user has progress in. */
    fun work(
        userId: String,
        sourceId: String,
        mangaId: String,
    ): List<ChapterProgress>

    fun works(
        userId: String,
        works: Set<MangaIdentity>,
    ): List<ChapterProgress>

    fun chapter(
        userId: String,
        chapter: ChapterIdentity,
    ): ChapterProgress?

    /**
     * Applies [change] in one transaction. With a [baseRevision] (0: no progress yet) a different
     * stored revision is a conflict and nothing changes; without one the change always applies.
     */
    fun save(
        userId: String,
        chapter: ChapterIdentity,
        change: ProgressChange,
        baseRevision: Long?,
        history: HistoryRecord? = null,
    ): ProgressSave

    /** Marks the chapters read in one transaction and returns those that changed. */
    fun markRead(
        userId: String,
        chapters: Collection<ChapterIdentity>,
    ): List<ChapterProgress>

    /** Marks the chapters unread in one transaction, clearing their positions, and returns those that changed. */
    fun markUnread(
        userId: String,
        chapters: Collection<ChapterIdentity>,
    ): List<ChapterProgress>

    /**
     * After a migration, gives every user who read a previous chapter the read state of its
     * equivalent, unless that user already has progress there. Returns the rows created.
     */
    fun carryRead(equivalents: Map<ChapterIdentity, ChapterIdentity>): Int
}
