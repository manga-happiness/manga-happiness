package app.mangahappiness.infrastructure.images

import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.ImageProbe
import app.mangahappiness.application.models.ImageRegion
import app.mangahappiness.application.models.ImageSplitPart
import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.application.ports.ImageSplitSession
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.infrastructure.storage.ImageHeaders
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * The libvips [ImageEngine]: a subprocess per probe, render or split session, with absolute paths,
 * a deadline and cancellation. The one-shot commands are checked by exit code because libvips
 * writes warnings to stderr even when it succeeds. Both outputs are drained so the process
 * never blocks on a full pipe, and only a bounded, sanitized excerpt of stderr reaches the debug log.
 * [downloadDirectory] holds the temporary folder of [verify] (the development command maps only it).
 */
class VipsImageEngine(
    private val command: VipsCommand,
    private val downloadDirectory: Path,
    private val cropTimeout: Duration = Duration.ofMinutes(1),
    private val copyTimeout: Duration = Duration.ofMinutes(5),
    private val probeTimeout: Duration = Duration.ofSeconds(30),
) : ImageEngine {
    override fun openSplit(
        source: Path,
        staging: Path,
        cancelled: () -> Boolean,
    ): ImageSplitSession {
        if (cancelled() || Thread.currentThread().isInterrupted) throw ImageEngineFailure(ImageEngineFailure.CANCELLED)
        val head = Files.newInputStream(source).use { it.readNBytes(HEAD_BYTES) }
        val format =
            ImageHeaders.detect(head)?.let(ImageFormat::ofExtension) ?: throw ImageEngineFailure(ImageEngineFailure.UNSUPPORTED_FORMAT)
        val budget = probeTimeout.toMillis().coerceIn(1, Int.MAX_VALUE.toLong()).toString()
        val arguments = listOf(source.toAbsolutePath().toString(), staging.toAbsolutePath().toString(), budget)
        val process =
            try {
                ProcessBuilder(command.tool(VipsCommand.SPLITTER) + arguments).start()
            } catch (_: IOException) {
                throw ImageEngineFailure(ImageEngineFailure.UNAVAILABLE)
            }
        val session = VipsSplitSession(process, cancelled, cropTimeout, probeTimeout)
        try {
            session.inspect(format)
            return session
        } catch (failure: Throwable) {
            session.close()
            throw failure
        }
    }

    override fun probe(file: Path): ImageProbe {
        val head = Files.newInputStream(file).use { it.readNBytes(HEAD_BYTES) }
        val format =
            ImageHeaders.detect(head)?.let(ImageFormat::ofExtension) ?: throw ImageEngineFailure(ImageEngineFailure.UNSUPPORTED_FORMAT)
        val fields =
            run("vipsheader", listOf("-a", file.toAbsolutePath().toString()), probeTimeout, { false }, OUTPUT_LIMIT)
                .lineSequence()
                .mapNotNull { line -> FIELD.matchEntire(line.trim())?.destructured?.let { (name, value) -> name to value } }
                .toMap()
        val width = fields["width"]?.toIntOrNull()
        val height = fields["height"]?.toIntOrNull()
        val pages = fields["n-pages"]?.toIntOrNull() ?: 1
        if (width == null || height == null || width <= 0 || height <= 0 || pages <= 0) {
            throw ImageEngineFailure(ImageEngineFailure.INVALID_ANSWER)
        }
        return ImageProbe(format, width, height, pages)
    }

    override fun render(
        source: Path,
        destination: Path,
        region: ImageRegion?,
        encoding: ImageEncoding,
        cancelled: () -> Boolean,
    ) {
        val saver = saver(destination, encoding)
        val input = "${source.toAbsolutePath()}[access=sequential,fail-on=error]"
        val output = "${destination.toAbsolutePath()}$saver"
        val arguments =
            if (region == null) {
                listOf("copy", input, output)
            } else {
                listOf(
                    "crop",
                    input,
                    output,
                    region.left.toString(),
                    region.top.toString(),
                    region.width.toString(),
                    region.height.toString(),
                )
            }
        try {
            run("vips", listOf("--vips-concurrency=1") + arguments, if (region == null) copyTimeout else cropTimeout, cancelled, 0)
            if (cancelled()) throw ImageEngineFailure(ImageEngineFailure.CANCELLED)
        } catch (failure: Throwable) {
            Files.deleteIfExists(destination)
            throw failure
        }
    }

    /**
     * Checks, before the backend serves requests, that libvips runs, reads JPEG, PNG, GIF, WebP and
     * AVIF and writes JPEG, WebP and PNG, with tiny embedded images in a temporary folder under the
     * download directory, removed afterwards. Throws an [IllegalStateException] naming what failed.
     */
    fun verify() {
        val version =
            try {
                run("vips", listOf("--version"), probeTimeout, { false }, OUTPUT_LIMIT).trim()
            } catch (failure: ImageEngineFailure) {
                throw unavailable("libvips could not run (${failure.code})")
            }
        if (!version.startsWith("vips-")) throw unavailable("libvips answered an unexpected version")
        val folder = downloadDirectory.toAbsolutePath().resolve("staging").resolve(CHECK_FOLDER)
        deleteTree(folder)
        Files.createDirectories(folder)
        try {
            val inputs =
                CHECK_FORMATS.associateWith { format ->
                    folder.resolve("pixel.${format.extension}").also { file ->
                        val resource = checkNotNull(javaClass.getResourceAsStream("/libvips-check/pixel.${format.extension}"))
                        resource.use { Files.copy(it, file) }
                    }
                }
            for ((format, file) in inputs) {
                step("read", format.name) { write(file, folder.resolve("read-${format.extension}.jpg"), ImageEncoding.Jpeg(CHECK_QUALITY)) }
            }
            step("read", ImageFormat.AVIF.name) {
                val probe = probe(inputs.getValue(ImageFormat.AVIF))
                if (probe.width != 1 || probe.height != 1) throw ImageEngineFailure(ImageEngineFailure.INVALID_ANSWER)
            }
            step("write", ImageFormat.WEBP.name) {
                write(inputs.getValue(ImageFormat.PNG), folder.resolve("write.webp"), ImageEncoding.Webp(CHECK_QUALITY))
            }
            step("write", ImageFormat.PNG.name) {
                write(inputs.getValue(ImageFormat.JPEG), folder.resolve("write.png"), ImageEncoding.Png)
            }
            step("split", ImageFormat.PNG.name) {
                val source = folder.resolve("split.png")
                val staging = Files.createDirectory(folder.resolve("split"))
                val pixel = inputs.getValue(ImageFormat.PNG).toString()
                run("vips", listOf("--vips-concurrency=1", "replicate", pixel, source.toString(), "1", "2"), cropTimeout, { false }, 0)
                val parts = List(2) { ImageSplitPart(1, ImageEncoding.Jpeg(CHECK_QUALITY)) }
                openSplit(source, staging) { false }.use { session ->
                    if (session.probe.width != 1 || session.probe.height != 2 || session.probe.animated || session.write(parts) != null) {
                        throw ImageEngineFailure(ImageEngineFailure.INVALID_ANSWER)
                    }
                    parts.forEachIndexed { index, part -> checkPixel(staging.resolve(part.stagingName(index)), ImageFormat.JPEG) }
                    session.finish()
                }
            }
            logger.info("libvips check passed ({})", version.lineSequence().first())
        } finally {
            deleteTree(folder)
        }
    }

    private fun step(
        operation: String,
        format: String,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (failure: ImageEngineFailure) {
            throw unavailable("libvips cannot $operation $format images (${failure.code})")
        } catch (failure: IOException) {
            throw unavailable("libvips cannot $operation $format images (${failure.javaClass.simpleName})")
        }
    }

    /** Renders [source] to [destination] and checks the written file's header: format and a 1x1 size. */
    private fun write(
        source: Path,
        destination: Path,
        encoding: ImageEncoding,
    ) {
        render(source, destination, null, encoding) { false }
        checkPixel(destination, checkNotNull(encoding.format))
    }

    private fun checkPixel(
        destination: Path,
        format: ImageFormat,
    ) {
        val head = Files.newInputStream(destination).use { it.readNBytes(ImageHeaders.HEADER_LIMIT) }
        if (ImageHeaders.detect(head) != format.extension || ImageHeaders.dimensions(head) != (1 to 1)) {
            throw ImageEngineFailure(ImageEngineFailure.INVALID_ANSWER)
        }
    }

    private fun unavailable(reason: String) = IllegalStateException("$reason; see the libvips section of CONTRIBUTING.md")

    /** The `[options]` suffix of the saver [encoding] selects; the extension of [destination] names that saver. */
    private fun saver(
        destination: Path,
        encoding: ImageEncoding,
    ): String {
        val extension = destination.fileName.toString().substringAfterLast('.', "")
        return when (encoding) {
            ImageEncoding.Keep -> {
                throw IllegalArgumentException("Keep is not rendered; the original file is kept")
            }

            is ImageEncoding.Jpeg -> {
                require(ImageFormat.ofExtension(extension) == ImageFormat.JPEG) { "A JPEG destination needs a JPEG extension" }
                // Alpha is flattened on white; quality 90 or more keeps full chroma (libvips' automatic subsampling).
                "[Q=${encoding.quality},optimize-coding,background=255 255 255,keep=icc]"
            }

            is ImageEncoding.Webp -> {
                require(ImageFormat.ofExtension(extension) == ImageFormat.WEBP) { "A WebP destination needs a WebP extension" }
                "[Q=${encoding.quality},keep=icc]"
            }

            ImageEncoding.Png -> {
                require(ImageFormat.ofExtension(extension) == ImageFormat.PNG) { "A PNG destination needs a PNG extension" }
                // Lossless, without a quality; alpha is kept (only JPEG flattens it).
                "[keep=icc]"
            }
        }
    }

    /**
     * Runs [tool] with [arguments] and answers its stdout (at most [outputLimit] bytes; 0 discards it).
     * A start failure, a non-zero exit, the [timeout] or [cancelled] stop the process tree and throw an
     * [ImageEngineFailure].
     */
    private fun run(
        tool: String,
        arguments: List<String>,
        timeout: Duration,
        cancelled: () -> Boolean,
        outputLimit: Int,
    ): String {
        if (cancelled()) throw ImageEngineFailure(ImageEngineFailure.CANCELLED)
        val process =
            try {
                ProcessBuilder(command.tool(tool) + arguments).start()
            } catch (_: IOException) {
                throw ImageEngineFailure(ImageEngineFailure.UNAVAILABLE)
            }
        // libvips reads no input: closing stdin lets a wrapper see the end of it.
        runCatching { process.outputStream.close() }
        val stdout = Drain(process.inputStream, outputLimit)
        val stderr = Drain(process.errorStream, ERROR_LIMIT)
        var finished = false
        try {
            val deadline = System.nanoTime() + timeout.toNanos()
            while (!process.waitFor(POLL_MILLIS, TimeUnit.MILLISECONDS)) {
                if (cancelled()) throw ImageEngineFailure(ImageEngineFailure.CANCELLED)
                if (System.nanoTime() >= deadline) throw ImageEngineFailure(ImageEngineFailure.TIMEOUT)
            }
            finished = true
            val exit = process.exitValue()
            stdout.await()
            stderr.await()
            if (exit != 0) {
                if (logger.isDebugEnabled) logger.debug("libvips {} exited with {}: {}", tool, exit, stderr.excerpt())
                throw ImageEngineFailure(ImageEngineFailure.FAILED)
            }
            return stdout.text()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw ImageEngineFailure(ImageEngineFailure.CANCELLED)
        } finally {
            if (!finished) stop(process)
        }
    }

    /** Stops the process and everything it started (the development command runs Docker below it), and waits for it. */
    private fun stop(process: Process) {
        process.descendants().forEach { it.destroyForcibly() }
        process.destroyForcibly().onExit().join()
    }

    /** Reads a stream to its end on a virtual thread, keeping at most [limit] bytes. */
    private class Drain(
        stream: InputStream,
        private val limit: Int,
    ) {
        private val kept = ByteArrayOutputStream()
        private val thread =
            Thread.ofVirtual().start {
                val buffer = ByteArray(8192)
                try {
                    stream.use {
                        while (true) {
                            val read = it.read(buffer)
                            if (read < 0) break
                            synchronized(kept) {
                                val room = limit - kept.size()
                                if (room > 0) kept.write(buffer, 0, minOf(room, read))
                            }
                        }
                    }
                } catch (_: IOException) {
                    // The process ended or was stopped: what was read is enough.
                }
            }

        /** Waits a bounded time for the end of the stream, which comes right after the process exits. */
        fun await() {
            thread.join(Duration.ofSeconds(DRAIN_SECONDS))
        }

        fun text(): String = synchronized(kept) { kept.toString(Charsets.UTF_8) }

        /** At most [EXCERPT] characters, printable only, for a debug record. */
        fun excerpt(): String =
            text()
                .take(EXCERPT)
                .map { if (it.isISOControl() || it == '\u007f') ' ' else it }
                .joinToString("")
                .replace(Regex(" {2,}"), " ")
                .trim()
    }

    private companion object {
        private val logger = LoggerFactory.getLogger(VipsImageEngine::class.java)
        private val FIELD = Regex("""^(width|height|n-pages):\s*(\d+)$""")
        private const val HEAD_BYTES = 64
        private const val POLL_MILLIS = 50L
        private const val OUTPUT_LIMIT = 64 * 1024
        private const val ERROR_LIMIT = 4 * 1024
        private const val EXCERPT = 512
        private const val DRAIN_SECONDS = 5L
        private const val CHECK_FOLDER = ".libvips-check"
        private const val CHECK_QUALITY = 80
        private val CHECK_FORMATS = listOf(ImageFormat.JPEG, ImageFormat.PNG, ImageFormat.GIF, ImageFormat.WEBP, ImageFormat.AVIF)

        /**
         * Removes [folder] and its files without following links or junctions: a link (or any other
         * reparse point) is itself removed, never what it points to.
         */
        private fun deleteTree(folder: Path) {
            val attributes =
                try {
                    Files.readAttributes(folder, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                } catch (_: NoSuchFileException) {
                    return
                }
            if (attributes.isDirectory && !attributes.isSymbolicLink && !attributes.isOther) {
                Files.list(folder).use { entries -> entries.toList() }.forEach(::deleteTree)
            }
            Files.deleteIfExists(folder)
        }
    }
}
