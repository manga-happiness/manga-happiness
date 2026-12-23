package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.ArchiveImage
import app.mangahappiness.application.models.ChapterVerification
import app.mangahappiness.application.models.ChapterVerificationStatus
import app.mangahappiness.application.models.CopyState
import app.mangahappiness.application.models.OutputImage
import app.mangahappiness.application.models.ReaderImageContent
import app.mangahappiness.application.models.StoredChapterArchive
import app.mangahappiness.application.ports.ChapterArchives
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.services.OutputLayoutBusinessService
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Reads the final outputs `LocalChapterProcessor` promotes under `{download-directory}/library` for
 * the reader. An output is read only at the relative path its downloaded chapter records, which must
 * be a place of the processor's layout for that id, only when its manifest names the downloaded
 * chapter (`downloadId`) and its files have the manifest's names, order and sizes, and never through
 * links or junctions. Their SHA-256 checksums were checked when the output was promoted: reading
 * never hashes them again, and only [verify] compares every file with its checksum, when asked. Whole
 * chapters for delivery are the CBZ as it is, or a CBZ the single CBZ writer streams from the images
 * the caller gives and the output's metadata.
 */
class LocalChapterOutputReader(
    path: Path,
) : ChapterOutputReader,
    ChapterArchives {
    private val files by lazy { ChapterOutputFiles(path) }
    private val archives by lazy { ChapterArchiveWriter(files) }

    private val root: Path
    private val library: Path
    private val validated =
        object : LinkedHashMap<String, Validated>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Validated>?) = size > CACHE_SIZE
        }

    private class Entry(
        val name: String,
        val image: OutputImage,
        val bytes: Long,
    )

    private class Validated(
        val signature: String,
        val entries: List<Entry>,
        val metadata: ComicInfoEntry?,
    )

    init {
        val absolute = path.toAbsolutePath().normalize()
        Files.createDirectories(absolute)
        // Same root as LocalChapterProcessor, so recorded output paths compare equal.
        root = absolute.toRealPath(NOFOLLOW_LINKS)
        library = root.resolve("library")
    }

    override fun images(chapter: DownloadedChapter): List<OutputImage>? = validate(chapter)?.entries?.map { it.image }

    override fun open(
        chapter: DownloadedChapter,
        index: Int,
    ): ReaderImageContent? {
        val current = validate(chapter) ?: return null
        val entry = current.entries.getOrNull(index) ?: return null
        val output = output(chapter) ?: return null
        val input = stream(output, chapter.cbz, entry.name, entry.bytes)
        if (input == null) {
            synchronized(validated) { validated.remove(cacheKey(chapter)) }
            return null
        }
        return ReaderImageContent(entry.image.contentType, entry.bytes, entry.image.checksum, input)
    }

    override fun verify(chapter: DownloadedChapter): ChapterVerification {
        val current = validate(chapter) ?: return ChapterVerification(ChapterVerificationStatus.UNREADABLE)
        val output = output(chapter) ?: return ChapterVerification(ChapterVerificationStatus.UNREADABLE)
        return try {
            val checksums =
                if (chapter.cbz) {
                    ZipFile(output.toFile()).use { zip ->
                        current.entries.map { entry ->
                            zip.getEntry(entry.name)?.let { file -> zip.getInputStream(file).use { digest(it, entry.bytes) } }
                        }
                    }
                } else {
                    current.entries.map { entry -> read(output, false, entry.name) { digest(it, entry.bytes) } }
                }
            val mismatched =
                current.entries.indices
                    .filter { checksums[it] != current.entries[it].image.checksum }
                    .map { it + 1 }
            val metadata = current.metadata != null && !ComicInfoEntry.verify(output, chapter.cbz, current.metadata)
            ChapterVerification(
                if (mismatched.isEmpty() && !metadata) ChapterVerificationStatus.VERIFIED else ChapterVerificationStatus.MISMATCH,
                current.entries.size,
                mismatched,
                metadata,
            )
        } catch (_: IOException) {
            ChapterVerification(ChapterVerificationStatus.UNREADABLE)
        }
    }

    override fun inspect(chapter: DownloadedChapter): CopyState {
        val place = OutputLayoutBusinessService.place(chapter.relativePath, chapter.id, chapter.cbz) ?: return CopyState.DAMAGED
        return try {
            // Without its library the volume is not there; that is not the same as a deleted chapter.
            if (!Files.readAttributes(library, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isDirectory) return CopyState.UNAVAILABLE
            val output = library.resolve(place.folder).resolve(place.output)
            if (!Files.exists(output, NOFOLLOW_LINKS)) {
                return if (Files.notExists(output, NOFOLLOW_LINKS)) CopyState.MISSING else CopyState.UNAVAILABLE
            }
            files.validate(output, ExpectedOutput(chapter.id, ManifestIdentity.of(chapter), chapter.cbz))
            CopyState.INTACT
        } catch (_: FileFailure) {
            CopyState.DAMAGED
        } catch (_: ZipException) {
            CopyState.DAMAGED
        } catch (_: EOFException) {
            CopyState.DAMAGED
        } catch (_: NoSuchFileException) {
            // The library itself, or a file the manifest declares.
            if (Files.isDirectory(library, NOFOLLOW_LINKS)) CopyState.DAMAGED else CopyState.UNAVAILABLE
        } catch (_: SerializationException) {
            CopyState.DAMAGED
        } catch (_: IOException) {
            CopyState.UNAVAILABLE
        }
    }

    override fun stored(chapter: DownloadedChapter): StoredChapterArchive? {
        if (!chapter.cbz) return null
        val current = validate(chapter) ?: return null
        val output = output(chapter) ?: return null
        val length =
            try {
                Files.size(output)
            } catch (_: IOException) {
                return null
            }
        return StoredChapterArchive(length, current.signature) { offset ->
            Files.newInputStream(output, NOFOLLOW_LINKS).also { it.skipNBytes(offset) }
        }
    }

    override fun write(
        chapter: DownloadedChapter,
        output: OutputStream,
        cancelled: () -> Boolean,
        images: Sequence<ArchiveImage>,
    ) {
        val current = validate(chapter) ?: throw FileFailure("STALE_OUTPUT")
        val place = output(chapter) ?: throw FileFailure("STALE_OUTPUT")
        val metadata =
            current.metadata?.let {
                read(place, chapter.cbz, ComicInfoWriter.NAME, it.bytes) { input -> input.readAllBytes() }
                    ?: throw FileFailure("STALE_OUTPUT")
            }
        archives.stream(output, current.metadata, cancelled) {
            images.forEach { copy(it.name, it.open) }
            if (metadata != null) write(ComicInfoWriter.NAME, metadata)
        }
    }

    /**
     * The structure of [chapter]'s output (its manifest, the names, order and sizes of its files and
     * their image headers), from the cache while its signature is unchanged. A cached folder checks
     * that its `ComicInfo.xml` still has the declared size, since a folder's signature does not cover
     * it; a CBZ's signature is the whole archive's. No file is hashed.
     */
    private fun validate(chapter: DownloadedChapter): Validated? {
        val output = output(chapter) ?: return null
        val cbz = chapter.cbz
        val key = cacheKey(chapter)
        val signature = signature(output, cbz) ?: return null
        val cached = synchronized(validated) { validated[key]?.takeIf { it.signature == signature } }
        return try {
            if (cached != null) {
                return cached.takeIf { cbz || ComicInfoEntry.present(output, it.metadata) }
            }
            val result = if (cbz) archive(output, chapter, signature) else folder(output, chapter, signature)
            result?.also { synchronized(validated) { validated[key] = it } }
        } catch (_: IOException) {
            null
        } catch (_: FileFailure) {
            null
        }
    }

    /** Validations are cached per downloaded chapter and place, with what identifies it in the manifest. */
    private fun cacheKey(chapter: DownloadedChapter): String =
        listOf(
            chapter.id,
            chapter.relativePath,
            chapter.sourceId,
            chapter.mangaId,
            chapter.chapterId,
            chapter.chapterNumber,
            chapter.chapterKey,
        ).joinToString("\u0000")

    /** The recorded output when it is a place of the processor's layout for this id and nothing on the way is a link. */
    private fun output(chapter: DownloadedChapter): Path? {
        if (!chapter.id.matches(DOWNLOAD_ID)) return null
        val place = OutputLayoutBusinessService.place(chapter.relativePath, chapter.id, chapter.cbz) ?: return null
        val output = library.resolve(place.folder).resolve(place.output).normalize()
        if (output.parent?.parent != library) return null
        val cbz = chapter.cbz
        val attributes =
            try {
                // The chapter may be moved to the folder of its work between any two of these looks at it.
                if (linked(library) || linked(output.parent)) return null
                Files.readAttributes(output, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: IOException) {
                return null
            }
        if (attributes.isSymbolicLink || attributes.isOther) return null
        if (cbz != attributes.isRegularFile || (!cbz && !attributes.isDirectory)) return null
        return output
    }

    private fun signature(
        output: Path,
        cbz: Boolean,
    ): String? =
        try {
            val target = if (cbz) output else output.resolve(MANIFEST)
            val attributes = Files.readAttributes(target, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!attributes.isRegularFile) return null
            val folder = if (cbz) "" else Files.getLastModifiedTime(output, NOFOLLOW_LINKS).toMillis().toString()
            "${attributes.size()}:${attributes.lastModifiedTime().toMillis()}:$folder"
        } catch (_: IOException) {
            null
        }

    private fun archive(
        output: Path,
        chapter: DownloadedChapter,
        signature: String,
    ): Validated? =
        ZipFile(output.toFile()).use { zip ->
            val manifest = zip.getEntry(MANIFEST) ?: return null
            val (listed, metadata) =
                manifest(zip.getInputStream(manifest).use { it.readNBytes(MANIFEST_LIMIT + 1) }, chapter)
                    ?: return null
            val names =
                zip
                    .entries()
                    .asSequence()
                    .map { it.name }
                    .toList()
            if (names != ComicInfoEntry.expectedNames(listed.map { it.first }, metadata) ||
                !ComicInfoEntry.present(zip, metadata)
            ) {
                return null
            }
            val entries =
                listed.map { (name, page, part) ->
                    val file = zip.getEntry(name) ?: return null
                    if (file.isDirectory || file.size != part.second) return null
                    entry(name, page, part) { zip.getInputStream(file) } ?: return null
                }
            Validated(signature, entries, metadata)
        }

    private fun folder(
        output: Path,
        chapter: DownloadedChapter,
        signature: String,
    ): Validated? {
        val manifestFile = output.resolve(MANIFEST)
        if (!Files.isRegularFile(manifestFile, NOFOLLOW_LINKS)) return null
        val (listed, metadata) =
            manifest(Files.newInputStream(manifestFile, NOFOLLOW_LINKS).use { it.readNBytes(MANIFEST_LIMIT + 1) }, chapter) ?: return null
        val names = Files.list(output).use { files -> files.map { it.fileName.toString() }.toList().toSet() }
        if (names != ComicInfoEntry.expectedNames(listed.map { it.first }, metadata).toSet() ||
            !ComicInfoEntry.present(output, metadata)
        ) {
            return null
        }
        val entries =
            listed.map { (name, page, part) ->
                val file = output.resolve(name)
                val attributes = Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                if (!attributes.isRegularFile || attributes.size() != part.second) return null
                entry(name, page, part) { Files.newInputStream(file, NOFOLLOW_LINKS) } ?: return null
            }
        return Validated(signature, entries, metadata)
    }

    private fun entry(
        name: String,
        page: Int,
        part: Triple<Int, Long, String>,
        open: () -> InputStream,
    ): Entry? {
        val extension = name.substringAfterLast('.')
        val type = ImageHeaders.contentType(extension) ?: return null
        val (width, height) = open().use { ImageHeaders.dimensions(it) } ?: return null
        return Entry(name, OutputImage(page, part.first + 1, width, height, type, part.third), part.second)
    }

    /**
     * Files of a manifest written by the processor for [chapter], in order: name, source page and
     * (part, bytes, checksum). Null when the manifest is foreign, malformed or out of order.
     */
    private fun manifest(
        bytes: ByteArray,
        chapter: DownloadedChapter,
    ): Pair<List<Triple<String, Int, Triple<Int, Long, String>>>, ComicInfoEntry?>? {
        if (bytes.size > MANIFEST_LIMIT) return null
        val value = runCatching { JsonValues.parse(bytes.toString(Charsets.UTF_8)) }.getOrNull() ?: return null
        if (value.field("version").intValue() != 1 || ManifestIdentity.downloadId(value) != chapter.id) return null
        // A manifest naming another chapter is a conflict, never served; one without `chapter` predates it.
        if (!ManifestIdentity.matches(value, ManifestIdentity.of(chapter))) return null
        val options = value.field("options")
        if (!options.field("saveAsCbz").isFlag() || options.field("saveAsCbz").flagValue() != chapter.cbz) return null
        val files = value.field("files") as? JsonArray ?: return null
        if (files.size !in 1..MAX_FILES) return null
        val listed =
            files.map {
                val name = scalar(it.field("name"))
                val checksum = scalar(it.field("checksum"))
                if (!it.field("page").isIntegral() || !it.field("part").isIntegral() ||
                    !it.field("bytes").isIntegral()
                ) {
                    return null
                }
                Triple(name, it.field("page").intValue(), Triple(it.field("part").intValue(), it.field("bytes").longValue(), checksum))
            }
        val names = listed.map { it.first }
        val pageCount = value.field("sourcePageCount").intValue()
        if (listed.any { !it.first.matches(NAME) || it.third.second <= 0 || !it.third.third.matches(SHA256) || it.third.first < 0 } ||
            names.distinct().size != names.size || names != names.sorted() ||
            listed.size != value.field("outputFileCount").intValue() ||
            listed.map { it.second }.distinct() != (0 until pageCount).toList()
        ) {
            return null
        }
        return listed to ComicInfoEntry.declared(value)
    }

    private fun <T> read(
        output: Path,
        cbz: Boolean,
        name: String,
        bytes: Long? = null,
        block: (InputStream) -> T,
    ): T? = stream(output, cbz, name, bytes)?.use(block)

    /** The file [name] of the output, when it exists and, with [bytes], still has that size. */
    private fun stream(
        output: Path,
        cbz: Boolean,
        name: String,
        bytes: Long? = null,
    ): InputStream? =
        try {
            if (cbz) {
                val zip = ZipFile(output.toFile())
                val entry = zip.getEntry(name)
                if (entry == null || entry.isDirectory || (bytes != null && entry.size != bytes)) {
                    zip.close()
                    null
                } else {
                    object : FilterInputStream(zip.getInputStream(entry)) {
                        override fun close() {
                            try {
                                super.close()
                            } finally {
                                zip.close()
                            }
                        }
                    }
                }
            } else {
                val file = output.resolve(name)
                val attributes = Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                if (!attributes.isRegularFile ||
                    (bytes != null && attributes.size() != bytes)
                ) {
                    null
                } else {
                    Files.newInputStream(file, NOFOLLOW_LINKS)
                }
            }
        } catch (_: IOException) {
            null
        }

    private fun digest(
        input: InputStream,
        expected: Long,
    ): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var count = 0L
        while (true) {
            val length = input.read(buffer)
            if (length < 0) break
            count += length
            if (count > expected) return null
            digest.update(buffer, 0, length)
        }
        return if (count == expected) HexFormat.of().formatHex(digest.digest()) else null
    }

    private fun linked(path: Path): Boolean {
        if (!Files.exists(path, NOFOLLOW_LINKS)) return true
        return Files.isSymbolicLink(path) || path.toRealPath() != path ||
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isOther
    }

    private companion object {
        val DOWNLOAD_ID = Regex("[A-Za-z0-9-]{1,128}")
        val NAME = Regex("[0-9]{6}__[0-9]{6}\\.(jpg|png|webp|gif|avif)")
        val SHA256 = Regex("[0-9a-f]{64}")
        const val MANIFEST = "manifest.json"
        const val MANIFEST_LIMIT = 32 * 1024 * 1024
        const val MAX_FILES = 100_000

        // Validations are small; the reading API lists whole works, so keep many of them.
        const val CACHE_SIZE = 4096
    }
}
