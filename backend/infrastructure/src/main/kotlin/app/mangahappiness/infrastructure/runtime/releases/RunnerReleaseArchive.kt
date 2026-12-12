package app.mangahappiness.infrastructure.runtime.releases

import app.mangahappiness.application.RunnerReleaseFailure
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Extracts a runner release archive (gzip USTAR, as `scripts/source-archive.mjs` writes it) into an
 * empty directory: regular files and directories only (no links or special entries), every path
 * under `runner/` with plain segments (no traversal, absolute paths, drive letters or case
 * conflicts), and bounded entries, file and expanded sizes. Nothing is executed or installed.
 */
internal object RunnerReleaseArchive {
    private const val BLOCK = 512
    private const val MAX_ENTRIES = 4096
    private const val MAX_FILE_BYTES = 64L * 1024 * 1024
    private const val MAX_EXPANDED_BYTES = 256L * 1024 * 1024
    private val SEGMENT = Regex("^[A-Za-z0-9@_+][A-Za-z0-9@._+-]{0,127}$")

    /** Extracts [archive] into [destination] (created, must not exist) and returns the number of files. */
    fun extract(
        archive: Path,
        destination: Path,
    ): Int {
        Files.createDirectory(destination)
        return try {
            GZIPInputStream(Files.newInputStream(archive), BLOCK * 16).use { unpack(Bounded(it), destination) }
        } catch (failure: RunnerReleaseFailure) {
            throw failure
        } catch (_: IOException) {
            invalid()
        }
    }

    private fun unpack(
        source: Bounded,
        destination: Path,
    ): Int {
        val seen = HashMap<String, Boolean>()
        val header = ByteArray(BLOCK)
        var files = 0
        while (true) {
            source.read(header)
            if (header.all { it == 0.toByte() }) return files
            if (seen.size >= MAX_ENTRIES) invalid()
            val checksum = header.indices.sumOf { if (it in 148..155) 32 else header[it].toInt() and 255 }
            if (number(header, 148, 156) != checksum.toLong() || field(header, 257, 262) != "ustar") invalid()
            val type = header[156]
            val directory = type == '5'.code.toByte()
            if (!directory && type != '0'.code.toByte() && type != 0.toByte()) invalid()
            val prefix = field(header, 345, 500)
            val base = field(header, 0, 100)
            val name = (if (prefix.isEmpty()) base else "$prefix/$base").removeSuffix("/")
            val segments = name.split('/')
            if (segments.first() != "runner" || segments.any { !SEGMENT.matches(it) || it == "." || it == ".." }) invalid()
            var parent = ""
            for ((index, segment) in segments.withIndex()) {
                parent = if (parent.isEmpty()) segment else "$parent/$segment"
                val key = parent.lowercase(Locale.ROOT)
                val last = index == segments.lastIndex
                val known = seen[key]
                if (last) {
                    if (known != null && (!directory || !known)) invalid()
                    seen[key] = directory
                } else {
                    if (known == false) invalid()
                    seen[key] = true
                }
            }
            val length = number(header, 124, 136)
            if (length > MAX_FILE_BYTES || (directory && length != 0L)) invalid()
            val target = destination.resolve(name).normalize()
            if (!target.startsWith(destination)) invalid()
            if (directory) {
                Files.createDirectories(target)
                continue
            }
            Files.createDirectories(target.parent)
            if (!Files.isDirectory(target.parent, NOFOLLOW_LINKS)) invalid()
            Files.newOutputStream(target, CREATE_NEW, WRITE).use { output ->
                source.copy(length) { bytes, count -> output.write(bytes, 0, count) }
            }
            source.skip((BLOCK - length % BLOCK) % BLOCK)
            files++
        }
    }

    private class Bounded(
        private val input: InputStream,
    ) {
        private val buffer = ByteArray(64 * 1024)
        private var expanded = 0L

        fun read(bytes: ByteArray) {
            if (input.readNBytes(bytes, 0, bytes.size) != bytes.size) throw EOFException()
            account(bytes.size)
        }

        fun copy(
            size: Long,
            write: (ByteArray, Int) -> Unit,
        ) {
            var remaining = size
            while (remaining > 0) {
                val count = input.readNBytes(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                if (count == 0) throw EOFException()
                account(count)
                write(buffer, count)
                remaining -= count
            }
        }

        fun skip(size: Long) = copy(size) { _, _ -> }

        private fun account(count: Int) {
            expanded += count
            if (expanded > MAX_EXPANDED_BYTES) invalid()
        }
    }

    private fun field(
        bytes: ByteArray,
        start: Int,
        end: Int,
    ): String {
        val stop = (start until end).firstOrNull { bytes[it] == 0.toByte() } ?: end
        val value = bytes.copyOfRange(start, stop)
        if (value.any { it < 0x20 || it >= 0x7f }) invalid()
        return String(value, Charsets.US_ASCII)
    }

    private fun number(
        bytes: ByteArray,
        start: Int,
        end: Int,
    ): Long {
        val value = field(bytes, start, end).trim()
        if (value.isEmpty() || value.any { it !in '0'..'7' }) invalid()
        return value.toLongOrNull(8) ?: invalid()
    }

    private fun invalid(): Nothing = throw RunnerReleaseFailure(RunnerReleaseFailure.INVALID_ARCHIVE)
}
