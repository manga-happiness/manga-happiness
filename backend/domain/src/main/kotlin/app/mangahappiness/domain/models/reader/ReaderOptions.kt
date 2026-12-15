package app.mangahappiness.domain.models.reader

/**
 * One complete set of reader options, used both for a user's default and for a per-work
 * customization. [doublePageStart] is 1-based over images in reading order, including split parts.
 */
data class ReaderOptions(
    val mode: ReaderMode = ReaderMode.AUTOMATIC,
    val direction: ReaderDirection = ReaderDirection.RTL,
    val doublePage: Boolean = false,
    val doublePageStart: Int = 1,
    val fit: ReaderFit = ReaderFit.SCREEN,
) {
    init {
        if (doublePageStart !in 1..MAX_DOUBLE_PAGE_START) throw ReaderRuleViolation(ReaderRuleViolation.INVALID_DOUBLE_PAGE_START)
    }

    companion object {
        /** Upper bound that keeps the value a sane image position; chapters never come close to it. */
        const val MAX_DOUBLE_PAGE_START = 100_000

        /** Automatic mode, Japanese direction, single page, start image 1 and fit to screen. */
        val DEFAULT = ReaderOptions()
    }
}
