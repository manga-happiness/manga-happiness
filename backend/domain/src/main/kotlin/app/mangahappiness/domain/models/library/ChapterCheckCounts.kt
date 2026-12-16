package app.mangahappiness.domain.models.library

/**
 * How many works of a chapter check ended in each outcome: [checked] (of which [withNews] found
 * new chapters), [failed], [skipped] and [pending] (planned and not checked yet, or never checked
 * when the run was interrupted).
 */
data class ChapterCheckCounts(
    val checked: Int = 0,
    val withNews: Int = 0,
    val failed: Int = 0,
    val skipped: Int = 0,
    val pending: Int = 0,
) {
    val total: Int get() = checked + failed + skipped + pending
}
