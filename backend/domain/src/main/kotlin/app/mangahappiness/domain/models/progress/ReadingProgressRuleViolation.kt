package app.mangahappiness.domain.models.progress

/** A chapter identity, position or reading state was rejected; [code] is a stable public error code. */
class ReadingProgressRuleViolation(
    val code: String,
) : RuntimeException("Reading progress rule: $code") {
    companion object {
        const val INVALID_CHAPTER = "INVALID_PROGRESS_CHAPTER"
        const val INVALID_POSITION = "INVALID_PROGRESS_POSITION"
        const val INVALID_STATE = "INVALID_PROGRESS_STATE"
        const val INVALID_REVISION = "INVALID_PROGRESS_REVISION"
    }
}
