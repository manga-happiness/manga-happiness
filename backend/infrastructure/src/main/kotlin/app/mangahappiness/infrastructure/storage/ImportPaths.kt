package app.mangahappiness.infrastructure.storage

import java.util.Locale

/**
 * Validation of the relative paths the chapter import receives, both the upload paths sent by the
 * browser and the entry names inside archives. A path is a list of `/`-separated segments; absolute
 * paths, drive letters, `.` and `..` segments, empty segments, control characters and names outside
 * a safe set of characters are refused. Nothing is ever resolved before it passes.
 */
internal object ImportPaths {
    const val MAX_LENGTH = 1024
    const val MAX_SEGMENT = 255
    const val MAX_DEPTH = 16

    val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif")
    val ARCHIVE_EXTENSIONS = setOf("cbz", "zip")
    const val COMIC_INFO = "comicinfo.xml"
    const val MANIFEST = "manifest.json"

    private val safe = Regex("""[\p{L}\p{M}\p{N} \-_.,()\[\]{}'!&+#@~%=;$^’`]+""")
    private val reserved =
        Regex("""^(?:con|prn|aux|nul|com[0-9]|lpt[0-9])(?:\..*)?$""", RegexOption.IGNORE_CASE)

    /** The segments of an upload path, or null when it is not a safe relative path. */
    fun upload(path: String): List<String>? {
        if (path.isEmpty() || path.length > MAX_LENGTH || path.contains('\\')) return null
        val segments = path.split('/')
        if (segments.size > MAX_DEPTH || segments.any { !safeSegment(it) }) return null
        return segments
    }

    /**
     * The segments of an archive entry name, with Windows separators read as `/`, or null when the
     * entry is absolute, leaves the archive or has an unsafe segment. Directory entries end with `/`.
     */
    fun entry(name: String): List<String>? {
        if (name.isEmpty() || name.length > MAX_LENGTH) return null
        val normalized = name.replace('\\', '/')
        if (normalized.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(normalized)) return null
        val segments = normalized.removeSuffix("/").split('/')
        if (segments.size > MAX_DEPTH || segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        if (segments.any { segment -> segment.any { it.code < 0x20 || it.code == 0x7f } }) return null
        return segments
    }

    fun extension(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun isImage(name: String): Boolean = extension(name) in IMAGE_EXTENSIONS

    fun isArchive(name: String): Boolean = extension(name) in ARCHIVE_EXTENSIONS

    fun isComicInfo(name: String): Boolean = name.lowercase(Locale.ROOT) == COMIC_INFO

    fun isManifest(name: String): Boolean = name.lowercase(Locale.ROOT) == MANIFEST

    /** Whether the import accepts a file of this name at all. */
    fun accepted(name: String): Boolean = isImage(name) || isArchive(name) || isComicInfo(name) || isManifest(name)

    private fun safeSegment(segment: String): Boolean =
        segment.isNotEmpty() && segment.length <= MAX_SEGMENT && segment != "." && segment != ".." &&
            !segment.endsWith('.') && !segment.endsWith(' ') && !segment.startsWith(' ') &&
            safe.matches(segment) && !reserved.matches(segment)
}
