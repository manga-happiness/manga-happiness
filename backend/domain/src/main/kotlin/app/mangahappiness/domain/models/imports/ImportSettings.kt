package app.mangahappiness.domain.models.imports

/**
 * Upload limits of the chapter import that administrators configure: bytes per file, bytes per
 * session, files per session and [maxPendingBytes], the space every pending import (drafts and the
 * queue) may take together. A file can never be larger than the whole session allows, and a session
 * never larger than every pending import together.
 */
data class ImportSettings(
    val maxFileBytes: Long = 2L * GIB,
    val maxSessionBytes: Long = 20L * GIB,
    val maxFiles: Int = 20_000,
    val maxPendingBytes: Long = maxOf(DEFAULT_PENDING_BYTES, maxSessionBytes),
) {
    init {
        require(maxFileBytes in MIN_FILE_BYTES..MAX_FILE_BYTES) { "Invalid file limit" }
        require(maxSessionBytes in maxFileBytes..MAX_SESSION_BYTES) { "Invalid session limit" }
        require(maxFiles in 1..MAX_FILES) { "Invalid file count limit" }
        require(maxPendingBytes in maxSessionBytes..MAX_SESSION_BYTES) { "Invalid pending space limit" }
    }

    companion object {
        const val GIB = 1024L * 1024 * 1024
        const val MIN_FILE_BYTES = 1024L * 1024
        const val MAX_FILE_BYTES = 1024L * GIB
        const val MAX_SESSION_BYTES = 16L * 1024 * GIB
        const val MAX_FILES = 1_000_000
        const val DEFAULT_PENDING_BYTES = 100L * GIB
    }
}
