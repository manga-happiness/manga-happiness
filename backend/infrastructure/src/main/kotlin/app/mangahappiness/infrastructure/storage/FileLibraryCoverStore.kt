package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.StoredCover
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryCoverPersistenceAdapter
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat

/**
 * One file per library entry under `{data-directory}/library-covers/{libraryId}.{extension}`, the extension
 * following the stored content type. A file is written to a temporary sibling and synced; it replaces the
 * entry's file only inside the transaction that updates its row, so a failed capture keeps the previous cover.
 * Files without a matching row and abandoned temporaries are swept.
 */
internal class FileLibraryCoverStore(
    path: Path,
    private val metadata: LibraryCoverPersistenceAdapter,
    private val now: () -> Long = System::currentTimeMillis,
    private val temporaryTtlMillis: Long = 3_600_000,
) : LibraryCoverStore {
    private val root: Path = path.toAbsolutePath().normalize()
    private val lock = Any()

    override fun cover(libraryId: String): StoredCover? = metadata.find(libraryId)?.takeIf(::present)

    override fun covers(): Map<String, StoredCover> = metadata.all().filter(::present).associateBy { it.libraryId }

    override fun covers(libraryIds: Collection<String>): Map<String, StoredCover> =
        metadata.findAll(libraryIds).filter(::present).associateBy { it.libraryId }

    override fun recorded(libraryIds: Collection<String>): Map<String, StoredCover> =
        metadata.findAll(libraryIds).associateBy { it.libraryId }

    override fun open(cover: StoredCover): InputStream? =
        try {
            Files.newInputStream(file(cover))
        } catch (_: NoSuchFileException) {
            null
        }

    override fun save(
        libraryId: String,
        expectedBindingRevision: Long,
        contentType: String,
        bytes: ByteArray,
        sourceCoverUrl: String?,
    ): StoredCover? {
        require(bytes.isNotEmpty())
        require(LIBRARY_ID.matches(libraryId)) { "Library ID is not a safe file name" }
        val extension = requireNotNull(EXTENSIONS[contentType]) { "Unsupported cover type" }
        val sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        Files.createDirectories(root)
        val temporary = Files.createTempFile(root, TEMPORARY_PREFIX, TEMPORARY_SUFFIX)
        try {
            FileChannel.open(temporary, WRITE).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            synchronized(lock) {
                val target = root.resolve("$libraryId.$extension")
                val replaced =
                    metadata.replace(
                        libraryId,
                        expectedBindingRevision,
                        sha256,
                        contentType,
                        bytes.size.toLong(),
                        sourceCoverUrl,
                        now(),
                    ) {
                        Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
                        syncDirectory()
                    } ?: return null
                // A cover of another type leaves its previous file behind under the old extension.
                replaced.previous
                    ?.let(::file)
                    ?.takeIf { it != target }
                    ?.let(Files::deleteIfExists)
                return replaced.cover
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    override fun remove(libraryId: String) {
        synchronized(lock) {
            metadata.delete(libraryId)
            sweepLocked()
        }
    }

    override fun sweep() {
        synchronized(lock) { sweepLocked() }
    }

    override fun usageBytes(): Long =
        synchronized(lock) {
            entries().filter { isCoverFile(it.fileName.toString()) }.sumOf(::regularSize)
        }

    override fun removeAll(): Long =
        synchronized(lock) {
            metadata.deleteAll()
            sweepLocked()
        }

    /** Deletes obsolete files and returns the bytes they took. */
    private fun sweepLocked(): Long {
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return 0
        val referenced = metadata.all().mapTo(mutableSetOf()) { file(it).fileName.toString() }
        val threshold = now() - temporaryTtlMillis
        var freed = 0L
        for (candidate in entries()) {
            val name = candidate.fileName.toString()
            val obsolete =
                when {
                    isCoverFile(name) -> {
                        name !in referenced
                    }

                    name.startsWith(TEMPORARY_PREFIX) && name.endsWith(TEMPORARY_SUFFIX) -> {
                        Files.getLastModifiedTime(candidate).toMillis() <= threshold
                    }

                    else -> {
                        false
                    }
                }
            if (obsolete) {
                val size = regularSize(candidate)
                if (Files.deleteIfExists(candidate)) freed += size
            }
        }
        return freed
    }

    private fun entries(): List<Path> {
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return emptyList()
        return Files.list(root).use { it.toList() }
    }

    private fun isCoverFile(name: String): Boolean = COVER.matches(name)

    private fun regularSize(path: Path): Long =
        try {
            val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (attributes.isRegularFile) attributes.size() else 0
        } catch (_: NoSuchFileException) {
            0
        }

    private fun present(cover: StoredCover): Boolean = Files.isRegularFile(file(cover))

    private fun file(cover: StoredCover): Path {
        require(LIBRARY_ID.matches(cover.libraryId))
        return root.resolve("${cover.libraryId}.${EXTENSIONS[cover.contentType] ?: "bin"}")
    }

    private fun syncDirectory() {
        try {
            FileChannel.open(root, READ).use { it.force(true) }
        } catch (_: IOException) {
            // Directory sync is unavailable on some platforms (Windows); the rename itself is atomic.
        }
    }

    private companion object {
        val EXTENSIONS =
            mapOf(
                "image/jpeg" to "jpg",
                "image/png" to "png",
                "image/webp" to "webp",
                "image/gif" to "gif",
                "image/avif" to "avif",
            )
        val LIBRARY_ID = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
        val COVER = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}\\.(jpg|png|webp|gif|avif|bin)")
        const val TEMPORARY_PREFIX = ".cover-"
        const val TEMPORARY_SUFFIX = ".tmp"
    }
}
