package app.mangahappiness.infrastructure.images

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * The real libvips of tests: `vips` on the `PATH`, or the development command in `MANGA_VIPS_COMMAND`
 * (whose files must be under `MANGA_DOWNLOAD_DIRECTORY`, the folder the `vips` container mounts), with
 * a fresh [directory] libvips can reach. [open] skips the test without libvips, unless
 * `MANGA_REQUIRE_VIPS=true` (CI) makes that a failure.
 */
internal class LibvipsTestEnvironment private constructor(
    val command: VipsCommand,
    val directory: Path,
) : AutoCloseable {
    /** Runs a libvips tool through the same command and answers its stdout. */
    fun tool(
        name: String,
        vararg arguments: String,
    ): String {
        val process = ProcessBuilder(command.tool(name) + arguments).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val output = process.inputStream.readAllBytes().toString(Charsets.UTF_8)
        assertTrue(process.waitFor(1, TimeUnit.MINUTES), "$name finished")
        assertEquals(0, process.exitValue(), "$name exit code")
        return output
    }

    /** The red, green and blue values of the pixel at [x], [y] of [file]. */
    fun pixel(
        file: Path,
        x: Int,
        y: Int,
    ): List<Double> =
        tool("vips", "getpoint", file.toAbsolutePath().toString(), x.toString(), y.toString())
            .trim()
            .split(Regex("\\s+"))
            .map { it.toDouble() }

    override fun close() {
        Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
    }

    companion object {
        fun open(): LibvipsTestEnvironment {
            val prefix = System.getenv(VipsCommand.ENVIRONMENT_VARIABLE)?.takeIf(String::isNotBlank)
            val root = Path.of(System.getProperty("manga.project.root") ?: ".")
            return if (prefix != null) {
                val downloads = System.getenv("MANGA_DOWNLOAD_DIRECTORY")?.takeIf(String::isNotBlank)
                available(
                    downloads != null,
                    "${VipsCommand.ENVIRONMENT_VARIABLE} needs MANGA_DOWNLOAD_DIRECTORY, the folder its container mounts",
                )
                val directory = Path.of(downloads!!).toAbsolutePath().resolve("vips-test-${UUID.randomUUID()}")
                LibvipsTestEnvironment(VipsCommand.of(prefix, root), Files.createDirectories(directory))
            } else {
                available(onPath(), "libvips is not on the PATH")
                LibvipsTestEnvironment(VipsCommand.DEFAULT, Files.createTempDirectory("vips-test"))
            }
        }

        private fun onPath(): Boolean =
            try {
                val process = ProcessBuilder("vips", "--version").redirectErrorStream(true).start()
                process.inputStream.readAllBytes()
                process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0
            } catch (_: IOException) {
                false
            }

        /** Skips the test when libvips is not available, or fails it when `MANGA_REQUIRE_VIPS=true`. */
        private fun available(
            condition: Boolean,
            reason: String,
        ) {
            if (condition) return
            if (System.getenv("MANGA_REQUIRE_VIPS") == "true") fail<Unit>("MANGA_REQUIRE_VIPS=true but $reason")
            assumeTrue(false, reason)
        }
    }
}
