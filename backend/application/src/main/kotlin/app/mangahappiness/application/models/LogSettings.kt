package app.mangahappiness.application.models

/** Size of the in-memory log buffer, set on "Configurações do servidor". */
data class LogSettings(
    val bufferMegabytes: Int = DEFAULT_MEGABYTES,
) {
    init {
        require(bufferMegabytes in MIN_MEGABYTES..MAX_MEGABYTES) { "Invalid log buffer size" }
    }

    val bufferBytes: Long get() = bufferMegabytes.toLong() * MEGABYTE

    companion object {
        const val DEFAULT_MEGABYTES = 4
        const val MIN_MEGABYTES = 1
        const val MAX_MEGABYTES = 64
        private const val MEGABYTE = 1024L * 1024
    }
}
