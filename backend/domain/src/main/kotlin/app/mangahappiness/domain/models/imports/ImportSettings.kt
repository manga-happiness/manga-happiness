package app.mangahappiness.domain.models.imports

/**
 * Upload limits of the chapter import that administrators configure: bytes per file, bytes per
 * session and files per session. A file can never be larger than the whole session allows.
 */
data class ImportSettings(
    val maxFileBytes: Long = 2L * GIB,
    val maxSessionBytes: Long = 20L * GIB,
    val maxFiles: Int = 20_000,
) {
    init {
        require(maxFileBytes in MIN_FILE_BYTES..MAX_FILE_BYTES) { "Invalid file limit" }
        require(maxSessionBytes in maxFileBytes..MAX_SESSION_BYTES) { "Invalid session limit" }
        require(maxFiles in 1..MAX_FILES) { "Invalid file count limit" }
    }

    companion object {
        const val GIB = 1024L * 1024 * 1024
        const val MIN_FILE_BYTES = 1024L * 1024
        const val MAX_FILE_BYTES = 1024L * GIB
        const val MAX_SESSION_BYTES = 16L * 1024 * GIB
        const val MAX_FILES = 1_000_000
    }
}
