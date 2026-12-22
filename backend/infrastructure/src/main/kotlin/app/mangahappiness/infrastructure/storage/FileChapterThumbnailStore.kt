package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.StoredChapterThumbnail
import app.mangahappiness.application.stores.ChapterThumbnailStore
import app.mangahappiness.infrastructure.storage.exposed.adapters.ChapterThumbnailPersistenceAdapter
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
 * One file per distinct image under `{data-directory}/chapter-thumbnails/{sha256}.{extension}`, so chapters
 * with the same thumbnail share it. A file is written once, to a temporary sibling that is synced and then
 * renamed, before (and outside) the transaction of the row that references it; files no row references (after a list replacement, a work
 * removal or a restore) and abandoned temporaries are swept outside any business transaction. Links and
 * anything but regular files are never followed, counted or deleted.
 */
internal class FileChapterThumbnailStore(
    path: Path,
    private val metadata: ChapterThumbnailPersistenceAdapter,
    private val now: () -> Long = System::currentTimeMillis,
    private val temporaryTtlMillis: Long = 3_600_000,
) : ChapterThumbnailStore {
    private val root: Path = path.toAbsolutePath().normalize()
    private val lock = Any()

    override fun thumbnail(
        libraryId: String,
        chapterId: String,
    ): StoredChapterThumbnail? = metadata.find(libraryId, chapterId)?.takeIf(::present)

    override fun recorded(libraryId: String): Map<String, StoredChapterThumbnail> = metadata.ofWork(libraryId).associateBy { it.chapterId }

    override fun open(thumbnail: StoredChapterThumbnail): InputStream? {
        val file = file(thumbnail)
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return null
        return try {
            Files.newInputStream(file)
        } catch (_: NoSuchFileException) {
            null
        }
    }

    override fun save(
        libraryId: String,
        chapterId: String,
        expectedBindingRevision: Long,
        sourceThumbnailUrl: String,
        contentType: String,
        bytes: ByteArray,
    ): StoredChapterThumbnail? {
        require(bytes.isNotEmpty())
        val extension = requireNotNull(EXTENSIONS[contentType]) { "Unsupported thumbnail type" }
        val sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        synchronized(lock) {
            // The file is placed before its row, outside the transaction; a refused row leaves it for the sweep,
            // which takes the same lock and so never removes a file between its write and its row.
            val target = root.resolve("$sha256.$extension")
            if (!Files.isRegularFile(target, NOFOLLOW_LINKS)) write(target, bytes)
            return metadata.replace(
                libraryId,
                chapterId,
                expectedBindingRevision,
                sourceThumbnailUrl,
                sha256,
                contentType,
                bytes.size.toLong(),
                now(),
            )
        }
    }

    override fun sweep() {
        synchronized(lock) { sweepLocked() }
    }

    override fun usageBytes(): Long =
        synchronized(lock) {
            entries().filter { THUMBNAIL.matches(it.fileName.toString()) }.sumOf(::regularSize)
        }

    override fun removeAll(): Long =
        synchronized(lock) {
            metadata.deleteAll()
            sweepLocked()
        }

    private fun write(
        target: Path,
        bytes: ByteArray,
    ) {
        Files.createDirectories(root)
        val temporary = Files.createTempFile(root, TEMPORARY_PREFIX, TEMPORARY_SUFFIX)
        try {
            FileChannel.open(temporary, WRITE).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
            syncDirectory()
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    /** Deletes files no thumbnail references and abandoned temporaries; returns the bytes they took. */
    private fun sweepLocked(): Long {
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return 0
        val referenced = metadata.referencedHashes()
        val threshold = now() - temporaryTtlMillis
        var freed = 0L
        for (candidate in entries()) {
            val name = candidate.fileName.toString()
            val regular = Files.isRegularFile(candidate, NOFOLLOW_LINKS)
            val obsolete =
                when {
                    !regular -> {
                        false
                    }

                    THUMBNAIL.matches(name) -> {
                        name.substringBefore('.') !in referenced
                    }

                    name.startsWith(TEMPORARY_PREFIX) && name.endsWith(TEMPORARY_SUFFIX) -> {
                        Files.getLastModifiedTime(candidate, NOFOLLOW_LINKS).toMillis() <= threshold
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

    private fun regularSize(path: Path): Long =
        try {
            val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (attributes.isRegularFile) attributes.size() else 0
        } catch (_: NoSuchFileException) {
            0
        }

    private fun present(thumbnail: StoredChapterThumbnail): Boolean = Files.isRegularFile(file(thumbnail), NOFOLLOW_LINKS)

    private fun file(thumbnail: StoredChapterThumbnail): Path {
        require(SHA256.matches(thumbnail.sha256))
        return root.resolve("${thumbnail.sha256}.${EXTENSIONS[thumbnail.contentType] ?: "bin"}")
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
        val SHA256 = Regex("[0-9a-f]{64}")
        val THUMBNAIL = Regex("[0-9a-f]{64}\\.(jpg|png|webp|gif|avif|bin)")
        const val TEMPORARY_PREFIX = ".thumbnail-"
        const val TEMPORARY_SUFFIX = ".tmp"
    }
}
