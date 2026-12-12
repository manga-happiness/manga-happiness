package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.ports.RealTimeConversionFiles
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.HexFormat
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [RealTimeConversionFiles] in the backend's own folder [directory] (`conversions/`, next to the
 * image overflow folder; never the library, the runtime volume or SQLite).
 *
 * [prepare] runs once at startup, before any request: it refuses a folder that is a symbolic link,
 * junction or other reparse point, creates it when missing (owner-only where POSIX permissions exist)
 * and deletes the files a previous process left, those matching its own naming pattern, never
 * following or deleting links. [create] makes a new file named by 128 random bits (`CREATE_NEW`,
 * owner-only where supported), so a name is never reused and a file belongs to one request; the
 * image engine writes next to it under `<stem>-<suffix>.<extension>`. [discard] deletes the regular
 * files of one stem; what cannot be deleted then goes at the next startup.
 */
class LocalRealTimeConversionFiles(
    directory: Path,
) : RealTimeConversionFiles {
    private val directory: Path = directory.toAbsolutePath().normalize()
    private val random = SecureRandom()
    private val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()
    private val prepared = AtomicBoolean(false)

    /**
     * Validates or creates the folder and deletes the owned leftovers; returns how many files were
     * deleted. Throws [IOException] when the folder is a link or not a plain directory.
     */
    fun prepare(): Int {
        if (Files.exists(directory, NOFOLLOW_LINKS)) {
            val attributes = Files.readAttributes(directory, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (attributes.isSymbolicLink || attributes.isOther || !attributes.isDirectory) {
                throw IOException("Real-time conversion directory is a link or not a directory")
            }
        } else {
            Files.createDirectories(directory, *directoryAttributes())
        }
        var deleted = 0
        Files.newDirectoryStream(directory).use { entries ->
            for (entry in entries) {
                if (delete(entry)) deleted++
            }
        }
        prepared.set(true)
        return deleted
    }

    override fun create(extension: String): Path {
        check(prepared.get()) { "Real-time conversion directory not prepared" }
        require(extension.matches(EXTENSION)) { "Invalid conversion file extension" }
        val stem = HexFormat.of().formatHex(ByteArray(STEM_BYTES).also(random::nextBytes))
        return Files.createFile(directory.resolve("$stem.$extension"), *fileAttributes())
    }

    override fun discard(file: Path) {
        val absolute = file.toAbsolutePath().normalize()
        if (absolute.parent != directory) return
        val stem = absolute.fileName.toString().substringBefore('.')
        if (!stem.matches(STEM)) return
        try {
            Files.newDirectoryStream(directory, "$stem*").use { entries -> entries.forEach(::delete) }
        } catch (_: IOException) {
            // Deleted at the next startup.
        }
    }

    /** Deletes [entry] when it is an owned regular file (never a link); true when it was deleted. */
    private fun delete(entry: Path): Boolean {
        if (!entry.fileName.toString().matches(NAME)) return false
        return try {
            val attributes = Files.readAttributes(entry, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            attributes.isRegularFile && !attributes.isSymbolicLink && Files.deleteIfExists(entry)
        } catch (_: IOException) {
            false
        }
    }

    private fun directoryAttributes(): Array<FileAttribute<*>> =
        if (posix) arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))) else emptyArray()

    private fun fileAttributes(): Array<FileAttribute<*>> =
        if (posix) arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))) else emptyArray()

    private companion object {
        const val STEM_BYTES = 16
        val STEM = Regex("[0-9a-f]{32}")
        val EXTENSION = Regex("[a-z0-9]{1,5}")
        val NAME = Regex("[0-9a-f]{32}(-[a-z]{1,16})?\\.[a-z0-9]{1,5}")
    }
}
