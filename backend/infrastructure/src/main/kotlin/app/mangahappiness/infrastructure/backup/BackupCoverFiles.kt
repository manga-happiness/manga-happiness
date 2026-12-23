package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.BackupFailure
import app.mangahappiness.infrastructure.storage.CoverFileNames
import app.mangahappiness.infrastructure.storage.ImageHeaders
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.io.path.name

/**
 * The cover files of backups and restores, in the covers folder [root] of the server. A stored
 * cover is only ever replaced by a rename, so a hard link to it keeps its bytes.
 */
internal class BackupCoverFiles(
    private val root: Path,
) {
    /** The bytes the stored covers take. */
    fun bytes(): Long = files(root).sumOf { Files.size(it) }

    /**
     * Links into [work] the covers whose file still is the image its row describes, and returns them.
     * Only a file that is gone or changed leaves a cover out; any other failure stops the backup.
     */
    fun gather(
        covers: List<BackupCover>,
        work: Path,
    ): List<BackupCover> {
        if (covers.isEmpty()) return emptyList()
        Files.createDirectories(work)
        return covers.filter { cover ->
            val name = CoverFileNames.of(cover.libraryId, cover.contentType) ?: return@filter false
            val file = root.resolve(name)
            try {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return@filter false
                val target = work.resolve(name)
                link(file, target)
                valid(Files.readAllBytes(target), cover).also { if (!it) Files.deleteIfExists(target) }
            } catch (_: NoSuchFileException) {
                false
            }
        }
    }

    /** Writes every file of [work] to [zip]; images do not compress, so they are only stored. */
    fun write(
        zip: ZipOutputStream,
        work: Path,
    ) {
        zip.setLevel(Deflater.NO_COMPRESSION)
        files(work).forEach { file ->
            zip.putNextEntry(ZipEntry(PREFIX + file.name))
            Files.copy(file, zip)
            zip.closeEntry()
        }
    }

    /**
     * Extracts the covers of [zip] to [target], which it replaces. Each entry must belong to one of
     * [covers] and be exactly what its row says, an image within the limit, and every row needs its
     * file: anything else is `BACKUP_CORRUPTED`.
     */
    fun extract(
        zip: ZipFile,
        covers: List<BackupCover>,
        target: Path,
    ) {
        FileBackupArchives.deleteTree(target)
        Files.createDirectories(target)
        val expected =
            covers.associateBy {
                PREFIX + (
                    CoverFileNames.of(
                        it.libraryId,
                        it.contentType,
                    ) ?: throw BackupFailure(BackupFailure.CORRUPTED)
                )
            }
        val entries = zip.entries().toList().filter { it.name.startsWith(PREFIX) }
        if (entries.size != expected.size || entries.mapTo(mutableSetOf()) { it.name } != expected.keys) {
            throw BackupFailure(BackupFailure.CORRUPTED)
        }
        for (entry in entries) {
            val cover = expected.getValue(entry.name)
            val bytes = zip.getInputStream(entry).use { it.readNBytes(MAX_BYTES + 1) }
            if (!valid(bytes, cover)) throw BackupFailure(BackupFailure.CORRUPTED)
            Files.write(target.resolve(entry.name.removePrefix(PREFIX)), bytes)
        }
    }

    /** Replaces [target] with links to every stored cover, for the local safety copy. */
    fun copyTo(target: Path) {
        val partial = target.resolveSibling("${target.fileName}.partial")
        FileBackupArchives.deleteTree(partial)
        Files.createDirectories(partial)
        files(root).forEach { link(it, partial.resolve(it.name)) }
        FileBackupArchives.deleteTree(target)
        Files.move(partial, target, ATOMIC_MOVE)
    }

    /** Whether [bytes] are what the row of [cover] describes and an image by their content, within the limit. */
    private fun valid(
        bytes: ByteArray,
        cover: BackupCover,
    ): Boolean =
        bytes.size <= MAX_BYTES && bytes.size.toLong() == cover.bytes && ImageHeaders.detect(bytes) != null && sha256(bytes) == cover.sha256

    private fun files(directory: Path): List<Path> {
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) return emptyList()
        return Files
            .list(directory)
            .use { it.toList() }
            .filter { CoverFileNames.isCover(it.name) && Files.isRegularFile(it, NOFOLLOW_LINKS) }
            .sorted()
    }

    /** A hard link, or a copy where the file system has none. */
    private fun link(
        source: Path,
        target: Path,
    ) {
        try {
            Files.createLink(target, source)
        } catch (_: IOException) {
            Files.copy(source, target)
        } catch (_: UnsupportedOperationException) {
            Files.copy(source, target)
        }
    }

    private fun sha256(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    companion object {
        const val PREFIX = "covers/"

        /** The limit of every cover the server stores. */
        const val MAX_BYTES = 8 * 1024 * 1024
    }
}
