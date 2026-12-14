package app.mangahappiness.infrastructure.images

import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * How the backend runs the libvips tools from the `PATH` (the image's
 * libvips), or, in development only, after the [prefix] read from [ENVIRONMENT_VARIABLE] (such as
 * `node scripts/dev-vips.mjs`, which runs them in a Docker container). The prefix is never exposed by
 * the API, the interface or the database, and [toString] never prints it.
 */
class VipsCommand(
    prefix: List<String> = emptyList(),
) {
    val prefix: List<String> = prefix.toList()

    init {
        require(this.prefix.all { it.isNotEmpty() && '\u0000' !in it }) { "$ENVIRONMENT_VARIABLE has an invalid argument" }
    }

    /** The command line that runs [tool], before its arguments. */
    fun tool(tool: String): List<String> {
        require(tool in TOOLS) { "Unknown libvips tool" }
        return prefix + tool
    }

    override fun toString(): String = "VipsCommand(development=${prefix.isNotEmpty()})"

    companion object {
        /** The only environment variable that may change the command; development only. */
        const val ENVIRONMENT_VARIABLE = "MANGA_VIPS_COMMAND"

        const val SPLITTER = "manga-vips-split"
        private val TOOLS = setOf("vips", "vipsheader", SPLITTER)
        private val WHITESPACE = Regex("""\s+""")

        /** The tools of the `PATH`, without a prefix. */
        val DEFAULT = VipsCommand()

        /**
         * The command for the prefix [value] split at whitespace; blank or absent means [DEFAULT]. An
         * argument naming an existing file relative to the backend's working directory [base] (such as
         * `scripts/dev-vips.mjs`) becomes absolute; every other argument is kept as written.
         */
        fun of(
            value: String?,
            base: Path = Path.of("").toAbsolutePath(),
        ): VipsCommand =
            value
                ?.trim()
                ?.takeIf(String::isNotEmpty)
                ?.let { text -> VipsCommand(text.split(WHITESPACE).map { absoluteIfFile(it, base) }) }
                ?: DEFAULT

        private fun absoluteIfFile(
            argument: String,
            base: Path,
        ): String {
            val path =
                try {
                    Path.of(argument)
                } catch (_: InvalidPathException) {
                    return argument
                }
            if (path.isAbsolute) return argument
            val resolved = base.resolve(path).normalize()
            return if (Files.isRegularFile(resolved)) resolved.toString() else argument
        }
    }
}
