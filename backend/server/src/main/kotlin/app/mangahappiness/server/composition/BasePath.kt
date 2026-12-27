package app.mangahappiness.server.composition

import java.net.URI

/**
 * The deployment prefix the whole application is served under, from `MANGA_BASE_PATH`
 * (`manga.base-path`): [prefix] is `""` at the root, otherwise a leading slash and no trailing one
 * (`/exemplo`). A reverse proxy forwards it unchanged; it is never read from request headers.
 */
class BasePath private constructor(
    val prefix: String,
) {
    val isRoot: Boolean get() = prefix.isEmpty()

    /** The `Path` attribute of the session cookie. */
    val cookiePath: String get() = "$prefix/"

    private val segments: List<String> = if (prefix.isEmpty()) emptyList() else prefix.removePrefix("/").split('/')

    /**
     * The path [segments][path] below the prefix, or `null` when [path] is outside it (the bare prefix
     * included). [path] holds the segments routing compares, so `/exemplo//api` is below `/exemplo`.
     */
    fun strip(path: List<String>): List<String>? =
        when {
            isRoot -> path
            path.size > segments.size && path.subList(0, segments.size) == segments -> path.drop(segments.size)
            else -> null
        }

    /** Whether the path [segments][path] are exactly the prefix, without its trailing slash. */
    fun isBare(path: List<String>): Boolean = !isRoot && path == segments

    /**
     * The public base of the application: the origin of [publicUrl] followed by the prefix. The path
     * of [publicUrl] must be empty, `/` or the prefix itself, otherwise startup fails.
     */
    fun publicBase(publicUrl: String): String {
        val uri = runCatching { URI(publicUrl) }.getOrNull()
        if (uri == null || uri.scheme == null || uri.rawAuthority.isNullOrBlank()) {
            // A value that is no absolute URL was accepted before; it only matters to the links it builds.
            check(isRoot) { "Configuration value $PUBLIC_URL_VARIABLE must be an absolute URL when $VARIABLE is set" }
            return publicUrl.trimEnd('/')
        }
        val path = uri.rawPath.orEmpty().trimEnd('/')
        check(path.isEmpty() || path == prefix) { "Configuration value $PUBLIC_URL_VARIABLE must have no path or the path of $VARIABLE" }
        return "${uri.scheme}://${uri.rawAuthority}$prefix"
    }

    override fun equals(other: Any?): Boolean = other is BasePath && other.prefix == prefix

    override fun hashCode(): Int = prefix.hashCode()

    override fun toString(): String = prefix

    companion object {
        const val VARIABLE = "MANGA_BASE_PATH"
        private const val PUBLIC_URL_VARIABLE = "MANGA_PUBLIC_URL"
        private val SEGMENT = Regex("""[A-Za-z0-9._~-]+""")

        val ROOT = BasePath("")

        /**
         * Normalizes [value]: blank or `/` is the root, and `exemplo`, `/exemplo` and `/exemplo/` are
         * `/exemplo`. Each segment holds only ASCII letters, digits, `.`, `_`, `~` or `-` and is never
         * `.` or `..`. An invalid value fails startup naming only the variable, never the value.
         */
        fun parse(value: String): BasePath {
            val trimmed = value.trim()
            if (trimmed.isEmpty() || trimmed == "/") return ROOT
            val body = trimmed.removePrefix("/").removeSuffix("/")
            val segments = body.split('/')
            check(body.isNotEmpty() && segments.all { SEGMENT.matches(it) && it != "." && it != ".." }) {
                "Configuration value $VARIABLE is not a valid path prefix"
            }
            return BasePath("/$body")
        }
    }
}
