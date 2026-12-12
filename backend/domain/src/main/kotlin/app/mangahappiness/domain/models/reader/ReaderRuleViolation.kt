package app.mangahappiness.domain.models.reader

/** A reader option or work key was rejected; [code] is a stable public error code. */
class ReaderRuleViolation(
    val code: String,
) : RuntimeException("Reader rule: $code") {
    companion object {
        const val INVALID_MODE = "INVALID_READER_MODE"
        const val INVALID_DIRECTION = "INVALID_READER_DIRECTION"
        const val INVALID_FIT = "INVALID_READER_FIT"
        const val INVALID_DOUBLE_PAGE_START = "INVALID_DOUBLE_PAGE_START"
        const val INVALID_WORK = "INVALID_READER_WORK"
    }
}
