package app.mangahappiness.domain.models.progress

/**
 * The screen last displayed in a chapter: the source page and split part of its first image, and
 * that image's index in the reading the position was saved from. Source page and part identify the
 * same page across online and downloaded readings; the index is only a fallback.
 */
data class ReadingPosition(
    val sourcePage: Int,
    val part: Int,
    val imageIndex: Int,
) {
    init {
        if (sourcePage !in 0..MAX || part !in 1..MAX || imageIndex !in 0..MAX) {
            throw ReadingProgressRuleViolation(ReadingProgressRuleViolation.INVALID_POSITION)
        }
    }

    private companion object {
        const val MAX = 100_000
    }
}
