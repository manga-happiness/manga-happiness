package app.mangahappiness.infrastructure.storage

import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.infrastructure.json.JsonValues
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Final outputs written exactly where and how `LocalChapterProcessor` promotes them, with one
 * image, for tests that need valid (or deliberately broken) downloads on disk.
 */
internal class DownloadedOutputs(
    val root: Path,
) {
    private val image: ByteArray by lazy { TestImages.png(8, 12) }

    /**
     * Writes the output of downloaded chapter [id] under `library/manga-work-12345678` and returns its
     * relative path. The manifest names [manifestId] as `downloadId` when [withDownloadId] and records
     * [chapter] when given; [broken] writes a file that does not match.
     * [pages] (file extension and bytes, one source page each) replace the single PNG image.
     */
    fun write(
        id: String,
        cbz: Boolean = false,
        manifestId: String = id,
        withDownloadId: Boolean = true,
        chapter: Map<String, String?>? = null,
        broken: Boolean = false,
        work: String = "manga-work-12345678",
        relative: String = "library/$work/chapter-c-$id${if (cbz) ".cbz" else ""}",
        pages: List<Pair<String, ByteArray>> = listOf("png" to image),
    ): String {
        val output = root.resolve(relative)
        Files.createDirectories(output.parent)
        val files = pages.mapIndexed { page, (extension, bytes) -> "%06d__000000.%s".format(page, extension) to bytes }
        val manifest =
            JsonValues
                .encode(
                    listOfNotNull(
                        "version" to 1,
                        ("downloadId" to manifestId).takeIf { withDownloadId },
                        chapter?.let { "chapter" to it },
                        "sourcePageCount" to files.size,
                        "outputFileCount" to files.size,
                        "options" to mapOf("saveAsCbz" to cbz, "splitTallImages" to false, "splitTargetHeightPx" to 4096),
                        "sourceChecksums" to files.map { sha256(it.second) },
                        "files" to
                            files.mapIndexed { page, (name, bytes) ->
                                mapOf("page" to page, "part" to 0, "name" to name, "bytes" to bytes.size, "checksum" to sha256(bytes))
                            },
                        "warnings" to emptyList<String>(),
                    ).toMap(),
                ).toByteArray()
        val written =
            files.mapIndexed { index, (name, bytes) ->
                name to if (broken && index == 0) bytes.copyOf().also { it[it.size - 1] = (it.last() + 1).toByte() } else bytes
            }
        if (cbz) {
            ZipOutputStream(Files.newOutputStream(output)).use { zip ->
                zip.setLevel(0)
                (written + ("manifest.json" to manifest)).forEach { (entry, content) ->
                    zip.putNextEntry(ZipEntry(entry).also { it.time = 0 })
                    zip.write(content)
                    zip.closeEntry()
                }
            }
        } else {
            Files.createDirectories(output)
            written.forEach { (name, bytes) -> Files.write(output.resolve(name), bytes) }
            Files.write(output.resolve("manifest.json"), manifest)
        }
        return relative
    }

    fun exists(relative: String): Boolean = Files.exists(root.resolve(relative))

    companion object {
        fun sha256(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        /** A downloaded chapter of `source`/`manga`, outside the library unless [libraryId] and [key] are given. */
        fun chapter(
            id: String,
            relativePath: String,
            chapterId: String = "chapter-$id",
            libraryId: String? = null,
            key: String? = null,
            cbz: Boolean = relativePath.endsWith(".cbz"),
            createdAt: Long = 1,
            origin: DownloadOrigin = DownloadOrigin.DOWNLOADED,
            sourceId: String = "source",
            mangaId: String = "manga",
            number: String? = null,
        ) = DownloadedChapter(
            id,
            libraryId,
            key,
            sourceId,
            mangaId,
            chapterId,
            number,
            "Work",
            "Chapter",
            relativePath,
            OutputFormat.of(cbz),
            1,
            0,
            origin,
            createdAt,
        )
    }
}
