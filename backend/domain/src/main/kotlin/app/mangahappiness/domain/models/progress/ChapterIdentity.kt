package app.mangahappiness.domain.models.progress

/**
 * A chapter by source, upstream work and upstream chapter id, as the reader opens it. Progress is
 * keyed by this identity, so library membership, detachment and re-downloads never change it.
 */
data class ChapterIdentity(
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
) {
    init {
        if (listOf(sourceId, mangaId, chapterId).any { it.isBlank() || it.length > MAX_ID }) {
            throw ReadingProgressRuleViolation(ReadingProgressRuleViolation.INVALID_CHAPTER)
        }
    }

    companion object {
        const val MAX_ID = 512
    }
}
