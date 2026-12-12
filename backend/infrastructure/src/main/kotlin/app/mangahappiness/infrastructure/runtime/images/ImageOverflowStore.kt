package app.mangahappiness.infrastructure.runtime.images

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.HexFormat
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * The backend's own directory of image overflow files and the quota shared by all of them.
 *
 * [prepare] runs once at startup: it refuses a directory that is a symbolic link, junction or
 * other reparse point, creates it when missing (owner-only where POSIX permissions exist) and
 * deletes leftover files that match its own naming pattern, never following or deleting links.
 * Each [create] makes a new file with a random name (`CREATE_NEW`, owner-only where supported);
 * names are never reused and a file belongs to one operation only. [reserve] and [release]
 * account the bytes held on disk against [quotaBytes], read on every reservation so a changed
 * setting applies at once to new reservations.
 */
class ImageOverflowStore(
    directory: Path,
    private val quotaBytes: () -> Long,
) {
    private val directory: Path = directory.toAbsolutePath().normalize()
    private val used = AtomicLong()
    private val prepared = AtomicBoolean(false)
    private val random = SecureRandom()
    private val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

    /** Bytes currently reserved by overflow files. */
    val usedBytes: Long get() = used.get()

    /**
     * Validates or creates the directory and deletes owned leftovers; returns how many files were
     * deleted. Throws [IOException] when the directory is a link or not a plain directory.
     */
    fun prepare(): Int {
        if (Files.exists(directory, NOFOLLOW_LINKS)) {
            val attributes = Files.readAttributes(directory, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (attributes.isSymbolicLink || attributes.isOther || !attributes.isDirectory) {
                throw IOException("Image overflow directory is a link or not a directory")
            }
        } else {
            Files.createDirectories(directory, *directoryAttributes())
        }
        var deleted = 0
        Files.newDirectoryStream(directory).use { entries ->
            for (entry in entries) {
                if (!entry.fileName.toString().matches(NAME)) continue
                val attributes = Files.readAttributes(entry, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                if (attributes.isSymbolicLink || attributes.isOther || !attributes.isRegularFile) continue
                if (Files.deleteIfExists(entry)) deleted++
            }
        }
        prepared.set(true)
        return deleted
    }

    /** Reserves [bytes] of the quota; false when that would exceed it. */
    fun reserve(bytes: Long): Boolean {
        require(bytes >= 0)
        while (true) {
            val current = used.get()
            val next = current + bytes
            if (next > quotaBytes()) return false
            if (used.compareAndSet(current, next)) return true
        }
    }

    /** Returns [bytes] previously obtained with [reserve]. */
    fun release(bytes: Long) {
        require(bytes >= 0)
        used.addAndGet(-bytes)
    }

    /** Creates a new empty overflow file, open for reading and writing. */
    fun create(): ImageOverflowFile {
        check(prepared.get()) { "Image overflow directory not prepared" }
        val name = "$PREFIX${HexFormat.of().formatHex(ByteArray(NAME_BYTES).also(random::nextBytes))}$SUFFIX"
        val path = directory.resolve(name)
        val channel =
            FileChannel.open(
                path,
                setOf<OpenOption>(StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE, NOFOLLOW_LINKS),
                *fileAttributes(),
            )
        return ImageOverflowFile(path, channel)
    }

    /** Closes and deletes [file]; only files of this directory with the owned name pattern. */
    fun delete(file: ImageOverflowFile) {
        try {
            file.channel.close()
        } catch (_: IOException) {
            // Closing failed; deleting below still removes the name.
        }
        val path = file.path
        if (path.parent != directory || !path.fileName.toString().matches(NAME)) return
        try {
            Files.deleteIfExists(path)
        } catch (_: IOException) {
            // Removed at the next startup cleanup.
        }
    }

    private fun directoryAttributes(): Array<FileAttribute<*>> =
        if (posix) arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))) else emptyArray()

    private fun fileAttributes(): Array<FileAttribute<*>> =
        if (posix) arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))) else emptyArray()

    companion object {
        private const val PREFIX = "image-overflow-"
        private const val SUFFIX = ".tmp"
        private const val NAME_BYTES = 16
        private val NAME = Regex("image-overflow-[0-9a-f]{32}\\.tmp")
    }
}
