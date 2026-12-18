package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.DownloadFiles
import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.models.StoredPage
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.infrastructure.runtime.images.DownloadStagingTarget
import app.mangahappiness.infrastructure.runtime.images.DownloadStagingTargets
import app.mangahappiness.infrastructure.runtime.images.StagedDownloadInput
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest

/**
 * Owns only the configured staging root. Source IDs and upstream paths never become filenames.
 *
 * Downloads announced with [expect] stream straight into `<job>/<page>-<operation>.stream.part`
 * ([open], called when the runner starts streaming); [receive] then validates that file and
 * promotes it atomically in place, so the bytes are written once. A partial file is never
 * promoted: failures, cancellation and truncation delete it, and [discardPartials] removes
 * leftovers of a previous process.
 */
class LocalDownloadFiles(
    path: Path,
    private val maxImageBytes: Long = 512L * 1024 * 1024,
) : DownloadFiles,
    DownloadStagingTargets {
    private val root: Path

    /** Announced downloads by operation id, until their bytes start streaming (bounded). */
    private val expected =
        object : LinkedHashMap<String, DownloadPage>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DownloadPage>?): Boolean = size > MAX_EXPECTED
        }

    init {
        val absolute = path.toAbsolutePath().normalize()
        rejectLinks(absolute)
        Files.createDirectories(absolute)
        root = absolute.toRealPath(NOFOLLOW_LINKS)
    }

    override fun expect(page: DownloadPage) {
        val operation = page.operationId ?: return
        if (!operation.matches(STORAGE_ID) || !page.jobId.matches(STORAGE_ID)) return
        synchronized(expected) { expected[operation] = page }
    }

    override fun open(operationId: String): DownloadStagingTarget? {
        val page = synchronized(expected) { expected.remove(operationId) } ?: return null
        val partial = streamPartial(page)
        rejectLinks(partial)
        val channel = FileChannel.open(partial, CREATE, TRUNCATE_EXISTING, WRITE, NOFOLLOW_LINKS)
        return DownloadStagingTarget(partial, channel, maxImageBytes) {
            runCatching { channel.close() }
            runCatching { Files.deleteIfExists(partial) }
        }
    }

    override fun receive(
        page: DownloadPage,
        image: SourceImage,
        cancelled: () -> Boolean,
    ): StoredPage {
        val directory = directory(page.jobId)
        val operation = page.operationId ?: throw FileFailure("MISSING_OPERATION")
        if (!operation.matches(STORAGE_ID)) throw FileFailure("INVALID_STORAGE_ID")
        val extension = extension(image.contentType)
        val destination = directory.resolve("%06d-%s.%s".format(page.index + 1, operation, extension))
        val staged = image.input as? StagedDownloadInput
        if (staged != null && staged.target.path == streamPartial(page)) return promote(staged.target, destination, image, cancelled)
        val partial = destination.resolveSibling("${destination.fileName}.part")
        rejectLinks(destination)
        rejectLinks(partial)
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        try {
            Files.newOutputStream(partial).buffered(64 * 1024).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (cancelled()) throw FileFailure("CANCELLED")
                    val length = image.input.read(buffer)
                    if (length < 0) break
                    count += length
                    if (count > maxImageBytes) throw FileFailure("IMAGE_TOO_LARGE")
                    output.write(buffer, 0, length)
                    digest.update(buffer, 0, length)
                }
            }
            if (cancelled()) throw FileFailure("CANCELLED")
            if (count == 0L || (image.contentLength != null && count != image.contentLength)) throw FileFailure("TRUNCATED_IMAGE")
            validate(partial, extension, count)
            FileChannel.open(partial, WRITE).use { it.force(true) }
            // Staging and complete page are on the same volume; no non-atomic fallback.
            Files.move(partial, destination, ATOMIC_MOVE)
            return StoredPage(
                root.relativize(destination).toString(),
                image.contentType,
                count,
                digest.digest().joinToString("") { "%02x".format(it) },
            )
        } finally {
            Files.deleteIfExists(partial)
        }
    }

    /**
     * Stores one image received by the chapter import for [page], like a downloaded image, except
     * that its type comes only from its first bytes, never from a name or a declared type. A file
     * whose bytes are not a complete JPEG, PNG, GIF, WebP or AVIF throws `INVALID_IMAGE_BYTES`.
     */
    fun adopt(
        page: DownloadPage,
        input: java.io.InputStream,
        cancelled: () -> Boolean,
    ): StoredPage {
        val directory = directory(page.jobId)
        val operation = page.operationId ?: throw FileFailure("MISSING_OPERATION")
        if (!operation.matches(Regex("[A-Za-z0-9-]{1,128}"))) throw FileFailure("INVALID_STORAGE_ID")
        val partial = directory.resolve("%06d-%s.part".format(page.index + 1, operation))
        rejectLinks(partial)
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        try {
            Files.newOutputStream(partial).buffered(64 * 1024).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (cancelled()) throw FileFailure("CANCELLED")
                    val length = input.read(buffer)
                    if (length < 0) break
                    count += length
                    if (count > maxImageBytes) throw FileFailure("IMAGE_TOO_LARGE")
                    output.write(buffer, 0, length)
                    digest.update(buffer, 0, length)
                }
            }
            if (count == 0L) throw FileFailure("INVALID_IMAGE_BYTES")
            val extension =
                ImageHeaders.detect(Files.newInputStream(partial).use { it.readNBytes(32) })
                    ?: throw FileFailure("INVALID_IMAGE_BYTES")
            validate(partial, extension, count)
            FileChannel.open(partial, WRITE).use { it.force(true) }
            val destination = directory.resolve("%06d-%s.%s".format(page.index + 1, operation, extension))
            rejectLinks(destination)
            Files.move(partial, destination, ATOMIC_MOVE)
            return StoredPage(
                root.relativize(destination).toString(),
                checkNotNull(ImageHeaders.contentType(extension)),
                count,
                digest.digest().joinToString("") { "%02x".format(it) },
            )
        } finally {
            Files.deleteIfExists(partial)
        }
    }

    /** Validates the streamed partial of [target] and moves it to [destination]; the bytes are not copied. */
    private fun promote(
        target: DownloadStagingTarget,
        destination: Path,
        image: SourceImage,
        cancelled: () -> Boolean,
    ): StoredPage {
        val partial = target.path
        rejectLinks(destination)
        try {
            if (cancelled()) throw FileFailure("CANCELLED")
            target.channel.force(true)
            target.channel.close()
            val count = Files.size(partial)
            if (count > maxImageBytes) throw FileFailure("IMAGE_TOO_LARGE")
            if (count == 0L || (image.contentLength != null && count != image.contentLength)) throw FileFailure("TRUNCATED_IMAGE")
            val extension = destination.fileName.toString().substringAfterLast('.')
            validate(partial, extension, count)
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(partial, NOFOLLOW_LINKS).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val length = input.read(buffer)
                    if (length < 0) break
                    digest.update(buffer, 0, length)
                }
            }
            if (cancelled()) throw FileFailure("CANCELLED")
            // Staging and complete page are on the same volume; no non-atomic fallback.
            Files.move(partial, destination, ATOMIC_MOVE)
            return StoredPage(
                root.relativize(destination).toString(),
                image.contentType,
                count,
                digest.digest().joinToString("") { "%02x".format(it) },
            )
        } finally {
            target.release()
        }
    }

    private fun streamPartial(page: DownloadPage): Path =
        directory(page.jobId).resolve(
            "%06d-%s.stream.part".format(
                page.index + 1,
                page.operationId ?: throw FileFailure("MISSING_OPERATION"),
            ),
        )

    private fun extension(contentType: String): String =
        when (
            contentType
                .lowercase()
                .substringBefore(';')
                .trim()
        ) {
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/avif" -> "avif"
            else -> throw FileFailure("INVALID_IMAGE_TYPE")
        }

    override fun verify(page: DownloadPage): Boolean =
        try {
            val file = resolve(page)
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) != page.bytes) {
                false
            } else {
                validate(file, file.fileName.toString().substringAfterLast('.'), Files.size(file))
                val digest = MessageDigest.getInstance("SHA-256")
                Files.newInputStream(file).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val length = input.read(buffer)
                        if (length < 0) break
                        digest.update(buffer, 0, length)
                    }
                }
                digest.digest().joinToString("") { "%02x".format(it) } == page.checksum
            }
        } catch (_: IOException) {
            false
        } catch (_: FileFailure) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }

    fun resolve(page: DownloadPage): Path {
        val value = page.fileName ?: throw FileFailure("MISSING_IMAGE_FILE")
        val resolved = root.resolve(value).normalize()
        if (resolved.parent != directory(page.jobId) || !resolved.startsWith(root)) throw FileFailure("INVALID_STORAGE_PATH")
        rejectLinks(resolved)
        return resolved
    }

    override fun discardPartials(jobId: String) {
        val directory = directory(jobId)
        Files.newDirectoryStream(directory, "*.part").use { entries ->
            for (file in entries) {
                rejectLinks(file)
                if (Files.isRegularFile(file, NOFOLLOW_LINKS)) Files.delete(file)
            }
        }
    }

    fun removeJob(jobId: String) {
        if (!jobId.matches(Regex("[A-Za-z0-9-]{1,128}"))) throw FileFailure("INVALID_STORAGE_ID")
        OwnedDownloadTree(root).delete(root.resolve(jobId))
    }

    private fun directory(jobId: String): Path {
        if (!jobId.matches(Regex("[A-Za-z0-9-]{1,128}"))) throw FileFailure("INVALID_STORAGE_ID")
        val directory = root.resolve(jobId)
        rejectLinks(directory)
        Files.createDirectories(directory)
        return directory
    }

    private fun validate(
        file: Path,
        extension: String,
        size: Long,
    ) {
        val head = Files.newInputStream(file).use { it.readNBytes(32) }

        fun ascii(
            start: Int,
            end: Int,
        ) = String(head.copyOfRange(start, end), Charsets.US_ASCII)

        // Tools and sites often leave a line break or zeros after an image's end; the image is whole,
        // so a short run of that padding is skipped before the end marker is looked for.
        val tail =
            FileChannel.open(file, READ).use { channel ->
                val length = minOf(size, (MAX_TRAILING_PADDING + END_MARKER_BYTES).toLong()).toInt()
                val buffer = ByteBuffer.allocate(length)
                channel.position(size - length)
                while (buffer.hasRemaining()) {
                    if (channel.read(buffer) < 0) break
                }
                buffer.array()
            }
        var padding = 0
        while (padding < MAX_TRAILING_PADDING && padding < tail.size && tail[tail.size - 1 - padding] in TRAILING_PADDING) padding++
        val end = size - padding

        fun ends(bytes: ByteArray): Boolean {
            val last = tail.size - padding
            return last >= bytes.size && tail.copyOfRange(last - bytes.size, last).contentEquals(bytes)
        }
        val valid =
            head.size >= 16 &&
                when (extension) {
                    "jpg" -> {
                        head[0] == 0xff.toByte() && head[1] == 0xd8.toByte() && ends(byteArrayOf(0xff.toByte(), 0xd9.toByte()))
                    }

                    "png" -> {
                        head.take(8).toByteArray().contentEquals(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10)) &&
                            ends(byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, 0xae.toByte(), 0x42, 0x60, 0x82.toByte()))
                    }

                    "gif" -> {
                        ascii(0, 6) in setOf("GIF87a", "GIF89a") && ends(byteArrayOf(0x3b))
                    }

                    "webp" -> {
                        ascii(0, 4) == "RIFF" && ascii(8, 12) == "WEBP" &&
                            Integer.toUnsignedLong(ByteBuffer.wrap(head, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int) + 8 in end..size
                    }

                    "avif" -> {
                        ascii(4, 8) == "ftyp" && (ascii(8, 12) in setOf("avif", "avis") || String(head, Charsets.US_ASCII).contains("avif"))
                    }

                    else -> {
                        false
                    }
                }
        if (!valid) throw FileFailure("INVALID_IMAGE_BYTES")
        // Only the header is read here: a cut, unreadable or zero-sized header makes the page invalid.
        Files.newInputStream(file).use { ImageHeaders.dimensions(it) } ?: throw FileFailure("INVALID_IMAGE_DIMENSIONS")
    }

    private companion object {
        const val MAX_EXPECTED = 4096

        /** The most padding (line breaks, spaces, zeros) accepted after an image's end marker. */
        const val MAX_TRAILING_PADDING = 4096

        /** The longest end marker checked, PNG's IEND chunk. */
        const val END_MARKER_BYTES = 12
        val TRAILING_PADDING = setOf<Byte>(0x00, 0x09, 0x0a, 0x0d, 0x20)
        val STORAGE_ID = Regex("[A-Za-z0-9-]{1,128}")
    }

    private fun rejectLinks(path: Path) {
        var current: Path? = path
        while (current != null) {
            if (Files.isSymbolicLink(current)) throw FileFailure("SYMLINK_STORAGE_PATH")
            current = current.parent
        }
    }
}
