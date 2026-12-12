package app.mangahappiness.domain.models.progress

/**
 * One user's progress in one chapter. [position] exists only while [state] is reading. [revision]
 * grows with every change and guards saves made from an older view of the progress.
 */
data class ChapterProgress(
    val chapter: ChapterIdentity,
    val state: ReadingState,
    val position: ReadingPosition?,
    val revision: Long,
    val updatedAt: Long,
) {
    init {
        require((state == ReadingState.READING) == (position != null))
        require(revision >= 1)
    }

    val read: Boolean get() = state == ReadingState.READ
}
