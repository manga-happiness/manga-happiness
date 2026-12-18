package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.ChapterImportFailure
import app.mangahappiness.application.ChapterImportFiles
import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.ImportInspection
import app.mangahappiness.application.models.ReceivedImportFile
import app.mangahappiness.application.models.StagedImportItem
import app.mangahappiness.domain.models.imports.ImportItemKind
import app.mangahappiness.domain.models.imports.ImportedChapterIdentity
import app.mangahappiness.domain.services.ChapterImportBusinessService
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.json.JsonArray
import org.w3c.dom.Element
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID
import java.util.zip.ZipException
import java.util.zip.ZipFile
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** Bounds of the archives the import reads; an archive beyond them is refused before anything is copied. */
data class ImportArchiveLimits(
    val maxEntries: Int = 10_000,
    val maxCompressionRatio: Long = 100,
    val ratioFloorBytes: Long = 1024 * 1024,
    val maxUncompressedBytes: Long = 4L * 1024 * 1024 * 1024,
    val maxImageBytes: Long = 512L * 1024 * 1024,
    val maxMetadataBytes: Int = ComicInfoWriter.MAX_BYTES,
    val maxManifestBytes: Int = 32 * 1024 * 1024,
)

/** The images of one item in natural order, open until closed (an archive stays open meanwhile). */
class ImportImages internal constructor(
    val images: List<ImportImage>,
    private val closing: AutoCloseable?,
) : AutoCloseable {
    override fun close() {
        closing?.close()
    }
}

/** One image of an item: its name inside the item, its declared size and a bounded reader of its bytes. */
class ImportImage internal constructor(
    val name: String,
    val bytes: Long,
    private val reader: () -> InputStream,
) {
    fun open(): InputStream = reader()
}

/**
 * Owns `{download-directory}/staging/imports`: one folder per session holding the upload under
 * `upload/`, written only through validated relative paths and never through links. Each name is
 * stored as [ImportPaths.encode] writes it and listed back as it was received. Archives are
 * read in place (never extracted): their entries are checked for unsafe names, count, size and
 * compression ratio, and each image is read through a bounded stream.
 */
class LocalChapterImportFiles(
    path: Path,
    private val limits: ImportArchiveLimits = ImportArchiveLimits(),
) : ChapterImportFiles {
    private val root: Path

    init {
        val absolute = path.toAbsolutePath().normalize()
        rejectLinks(absolute)
        Files.createDirectories(absolute)
        root = absolute.toRealPath(NOFOLLOW_LINKS)
    }

    override fun receive(
        sessionId: String,
        path: String,
        input: InputStream,
        maxBytes: Long,
    ): ReceivedImportFile {
        val segments = ImportPaths.upload(path)
        val name = path.substringAfterLast('/')
        if (!ImportPaths.accepted(name)) throw ChapterImportFailure(ChapterImportFailure.UNSUPPORTED_FILE)
        // Loose images and metadata belong to a folder; only archives may sit at the top of the upload.
        if (segments.size == 1 && !ImportPaths.isArchive(name)) throw ChapterImportFailure(ChapterImportFailure.INVALID_PATH)
        val target = target(upload(sessionId, create = true), segments)
        if (Files.exists(target, NOFOLLOW_LINKS) && !Files.isRegularFile(target, NOFOLLOW_LINKS)) {
            throw ChapterImportFailure(ChapterImportFailure.INVALID_PATH)
        }
        val partial = target.resolveSibling(".${UUID.randomUUID()}$PARTIAL")
        var count = 0L
        try {
            Files.newOutputStream(partial).buffered(64 * 1024).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val length = input.read(buffer)
                    if (length < 0) break
                    count += length
                    if (count > maxBytes) throw ChapterImportFailure(ChapterImportFailure.FILE_TOO_LARGE, maxBytes)
                    output.write(buffer, 0, length)
                }
            }
            FileChannel.open(partial, WRITE).use { it.force(true) }
            val replaced = if (Files.isRegularFile(target, NOFOLLOW_LINKS)) Files.size(target) else null
            Files.move(partial, target, ATOMIC_MOVE, REPLACE_EXISTING)
            return ReceivedImportFile(path, count, replaced)
        } finally {
            Files.deleteIfExists(partial)
        }
    }

    override fun items(sessionId: String): List<StagedImportItem> {
        val upload = upload(sessionId, create = false)
        if (!Files.isDirectory(upload, NOFOLLOW_LINKS)) return emptyList()
        val archives = mutableListOf<StagedImportItem>()
        val folders = linkedMapOf<Path, Long>()
        val withImages = mutableSetOf<Path>()
        Files.walkFileTree(
            upload,
            emptySet(),
            ImportPaths.MAX_DEPTH + 1,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(
                    directory: Path,
                    attributes: BasicFileAttributes,
                ): FileVisitResult =
                    if (attributes.isSymbolicLink ||
                        attributes.isOther ||
                        (directory != upload && ImportPaths.decode(directory.fileName.toString()) == null)
                    ) {
                        FileVisitResult.SKIP_SUBTREE
                    } else {
                        FileVisitResult.CONTINUE
                    }

                override fun visitFile(
                    file: Path,
                    attributes: BasicFileAttributes,
                ): FileVisitResult {
                    if (!attributes.isRegularFile) return FileVisitResult.CONTINUE
                    val stored = file.fileName.toString()
                    if (stored.endsWith(PARTIAL)) return FileVisitResult.CONTINUE
                    val name = ImportPaths.decode(stored) ?: return FileVisitResult.CONTINUE
                    when {
                        ImportPaths.isArchive(name) -> {
                            archives += StagedImportItem(relative(upload, file), ImportItemKind.ARCHIVE, attributes.size())
                        }

                        ImportPaths.isImage(name) || ImportPaths.isComicInfo(name) || ImportPaths.isManifest(name) -> {
                            folders.merge(file.parent, attributes.size(), Long::plus)
                            if (ImportPaths.isImage(name)) withImages.add(file.parent)
                        }
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
        val folderItems =
            folders.filterKeys { it in withImages && it != upload }.map { (folder, bytes) ->
                StagedImportItem(relative(upload, folder), ImportItemKind.FOLDER, bytes)
            }
        return (archives + folderItems).sortedWith(compareBy(ChapterImportBusinessService.naturalOrder) { it.path })
    }

    override fun inspect(
        sessionId: String,
        item: StagedImportItem,
    ): ImportInspection =
        try {
            images(sessionId, item).use { opened ->
                if (opened.images.isEmpty()) return ImportInspection(0, NO_IMAGES)
                for (image in opened.images) {
                    val head = image.open().use { it.readNBytes(32) }
                    if (ImageHeaders.detect(head) == null) return ImportInspection(opened.images.size, INVALID_IMAGE)
                }
                val metadata = metadata(sessionId, item)
                ImportInspection(
                    opened.images.size,
                    identity = metadata.manifest?.let { identity(it, opened.images) },
                    comicSeries = metadata.comicInfo?.series,
                    comicNumber = metadata.comicInfo?.number,
                    comicTitle = metadata.comicInfo?.title,
                )
            }
        } catch (failure: FileFailure) {
            ImportInspection(0, failure.code)
        } catch (_: ZipException) {
            ImportInspection(0, ARCHIVE_UNREADABLE)
        } catch (_: IOException) {
            ImportInspection(0, ITEM_UNREADABLE)
        }

    /**
     * The images of [item] in natural order of their names inside it. An archive with an unsafe
     * entry, too many entries, too many bytes or an entry compressed beyond the ratio limit throws
     * [FileFailure] before any image is read.
     */
    fun images(
        sessionId: String,
        item: StagedImportItem,
    ): ImportImages {
        val location = location(sessionId, item)
        if (item.kind == ImportItemKind.FOLDER) {
            val attributes = Files.readAttributes(location, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!attributes.isDirectory) throw FileFailure(ITEM_UNREADABLE)
            val files =
                listed(location).filter { (file, name) ->
                    ImportPaths.isImage(name) &&
                        Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isRegularFile
                }
            val images =
                files
                    .sortedWith(compareBy(ChapterImportBusinessService.naturalOrder) { it.second })
                    .map { (file, name) ->
                        val size = Files.size(file)
                        if (size > limits.maxImageBytes) throw FileFailure("IMAGE_TOO_LARGE")
                        ImportImage(name, size) { bounded(Files.newInputStream(file, NOFOLLOW_LINKS), size) }
                    }
            return ImportImages(images, null)
        }
        val zip = ZipFile(location.toFile())
        try {
            val entries = checkedEntries(zip)
            val images =
                entries
                    .filter { (name, entry) -> !entry.isDirectory && ImportPaths.isImage(name) }
                    .sortedWith(compareBy(ChapterImportBusinessService.naturalOrder) { it.first })
                    .map { (name, entry) -> ImportImage(name, entry.size) { bounded(zip.getInputStream(entry), entry.size) } }
            return ImportImages(images, zip)
        } catch (failure: Exception) {
            zip.close()
            throw failure
        }
    }

    /**
     * The upload folder of session [sessionId], created when missing, for a restore that hands an
     * existing output to the import pipeline; the session is removed with [discard]. Files are
     * placed in it only through [uploadPath], so their names are stored as an upload's are.
     */
    fun uploadFolder(sessionId: String): Path = upload(sessionId, create = true)

    /**
     * Where a file listed as the relative [path] goes in the upload folder of session [sessionId],
     * with its folders created: the names encoded as for [receive], so [items] lists it as [path].
     * Throws [ChapterImportFailure] like [receive] for an unsafe or too long path.
     */
    fun uploadPath(
        sessionId: String,
        path: String,
    ): Path = target(upload(sessionId, create = true), ImportPaths.upload(path))

    override fun keep(
        sessionId: String,
        paths: Set<String>,
    ) {
        val upload = upload(sessionId, create = false)
        if (!Files.isDirectory(upload, NOFOLLOW_LINKS)) return
        val entries = Files.walk(upload).use { walk -> walk.toList() }
        // Files first, then folders from the deepest, so a folder left empty goes too.
        for (file in entries.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }) {
            val name = runCatching { relative(upload, file) }.getOrNull()
            val kept = name != null && (name in paths || name.substringBeforeLast('/', "") in paths)
            if (!kept) Files.delete(file)
        }
        for (folder in entries.filter { it != upload && Files.isDirectory(it, NOFOLLOW_LINKS) }.sortedByDescending { it.nameCount }) {
            Files.list(folder).use { if (it.findAny().isEmpty) Files.delete(folder) }
        }
    }

    override fun discard(sessionId: String) {
        val folder = session(sessionId)
        OwnedDownloadTree(root).delete(folder)
    }

    /** [segments] (already encoded) resolved below [upload] without links, with the parent folders created. */
    private fun target(
        upload: Path,
        segments: List<String>,
    ): Path {
        var target = upload
        for (segment in segments) {
            target = target.resolve(segment)
            rejectLinkedDirectory(target, upload)
        }
        if (!target.normalize().startsWith(upload) || target == upload) throw ChapterImportFailure(ChapterImportFailure.INVALID_PATH)
        Files.createDirectories(target.parent)
        return target
    }

    /** The entries of [folder] with the names they were received as; entries the import did not write are left out. */
    private fun listed(folder: Path): List<Pair<Path, String>> =
        Files.list(folder).use { list ->
            list.toList().mapNotNull { file -> ImportPaths.decode(file.fileName.toString())?.let { file to it } }
        }

    override fun sessions(): List<String> =
        Files.newDirectoryStream(root).use { entries ->
            entries.map { it.fileName.toString() }.filter { it.matches(SESSION_ID) }
        }

    /** Validated entries of an archive with their normalized names. */
    private fun checkedEntries(zip: ZipFile): List<Pair<String, java.util.zip.ZipEntry>> {
        if (zip.size() > limits.maxEntries) throw FileFailure(ARCHIVE_TOO_MANY_ENTRIES)
        var total = 0L
        val entries =
            zip.entries().asSequence().toList().map { entry ->
                val segments = ImportPaths.entry(entry.name) ?: throw FileFailure(ARCHIVE_UNSAFE_ENTRY)
                if (!entry.isDirectory) {
                    if (entry.size < 0 || entry.compressedSize < 0) throw FileFailure(ARCHIVE_UNREADABLE)
                    if (entry.size > limits.ratioFloorBytes && entry.size > entry.compressedSize * limits.maxCompressionRatio) {
                        throw FileFailure(ARCHIVE_COMPRESSION_RATIO)
                    }
                    if (ImportPaths.isImage(segments.last()) && entry.size > limits.maxImageBytes) throw FileFailure("IMAGE_TOO_LARGE")
                    total += entry.size
                    if (total > limits.maxUncompressedBytes) throw FileFailure(ARCHIVE_TOO_LARGE)
                }
                segments.joinToString("/") to entry
            }
        if (entries.map { it.first.lowercase() }.distinct().size != entries.size) throw FileFailure(ARCHIVE_UNSAFE_ENTRY)
        return entries
    }

    private class Metadata(
        val manifest: ByteArray?,
        val comicInfo: ComicFields?,
    )

    /** What the import reads from a `ComicInfo.xml`. */
    private class ComicFields(
        val series: String?,
        val number: String?,
        val title: String?,
    )

    /** The platform manifest and the `ComicInfo.xml` of an item, at its top level, read with bounded sizes. */
    private fun metadata(
        sessionId: String,
        item: StagedImportItem,
    ): Metadata {
        val location = location(sessionId, item)
        if (item.kind == ImportItemKind.FOLDER) {
            val files = listed(location)
            val manifest = files.firstOrNull { ImportPaths.isManifest(it.second) }?.let { read(it.first, limits.maxManifestBytes) }
            val comic = files.firstOrNull { ImportPaths.isComicInfo(it.second) }?.let { read(it.first, limits.maxMetadataBytes) }
            return Metadata(manifest, comic?.let(::comicInfo))
        }
        return ZipFile(location.toFile()).use { zip ->
            val entries = checkedEntries(zip)

            fun top(predicate: (String) -> Boolean) =
                entries.filter { (name, entry) -> !entry.isDirectory && predicate(name.substringAfterLast('/')) }.minByOrNull {
                    it.first.count { c ->
                        c ==
                            '/'
                    }
                }
            val manifest =
                top(ImportPaths::isManifest)?.takeIf { !it.first.contains('/') }?.let { (_, entry) ->
                    boundedRead(zip.getInputStream(entry), limits.maxManifestBytes)
                }
            val comic = top(ImportPaths::isComicInfo)?.let { (_, entry) -> boundedRead(zip.getInputStream(entry), limits.maxMetadataBytes) }
            Metadata(manifest, comic?.let(::comicInfo))
        }
    }

    /**
     * The chapter identity of a platform manifest when it is exact: version 1 with a well-formed
     * `chapter`, and the item's images are exactly the files it lists, with their sizes and SHA-256.
     */
    private fun identity(
        manifest: ByteArray,
        images: List<ImportImage>,
    ): ImportedChapterIdentity? {
        val value = runCatching { JsonValues.parse(manifest.toString(Charsets.UTF_8)) }.getOrNull() ?: return null
        if (value.field("version").intValue() != 1) return null
        val identity = ManifestIdentity.read(value) ?: return null
        val files = value.field("files") as? JsonArray ?: return null
        val listed =
            files.map {
                Triple(scalar(it.field("name")), it.field("bytes").longValue(), scalar(it.field("checksum")))
            }
        if (listed.map { it.first } != images.map { it.name }) return null
        for ((image, expected) in images.zip(listed)) {
            if (image.bytes != expected.second || image.open().use { sha256(it) } != expected.third) return null
        }
        return ImportedChapterIdentity(identity.sourceId, identity.mangaId, identity.chapterId, identity.number, identity.key)
    }

    /** `Series`, `Number` and `Title` of a `ComicInfo.xml`, parsed without DTDs or external entities. */
    private fun comicInfo(bytes: ByteArray): ComicFields? =
        runCatching {
            val factory =
                DocumentBuilderFactory.newInstance().apply {
                    setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                    setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                    setFeature("http://xml.org/sax/features/external-general-entities", false)
                    setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                    setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
                    setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
                    isXIncludeAware = false
                    isExpandEntityReferences = false
                }
            val document = factory.newDocumentBuilder().parse(bytes.inputStream())
            val rootElement = document.documentElement

            fun child(name: String): String? {
                val nodes = rootElement.childNodes
                for (index in 0 until nodes.length) {
                    val node = nodes.item(index)
                    if (node is Element && node.tagName.equals(name, ignoreCase = true)) {
                        return node.textContent
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                            ?.take(MAX_TEXT)
                    }
                }
                return null
            }
            ComicFields(child("Series"), child("Number"), child("Title"))
        }.getOrNull()?.takeIf { it.series != null || it.number != null || it.title != null }

    private fun read(
        file: Path,
        limit: Int,
    ): ByteArray? {
        val attributes = Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!attributes.isRegularFile || attributes.size() > limit) return null
        return Files.newInputStream(file, NOFOLLOW_LINKS).use { boundedRead(it, limit) }
    }

    private fun boundedRead(
        input: InputStream,
        limit: Int,
    ): ByteArray? = input.use { it.readNBytes(limit + 1) }.takeIf { it.size <= limit }

    /** A reader that fails once more than [expected] bytes arrive, so a lying archive header cannot inflate further. */
    private fun bounded(
        input: InputStream,
        expected: Long,
    ): InputStream =
        object : FilterInputStream(input) {
            private var count = 0L

            override fun read(): Int {
                val value = super.read()
                if (value >= 0 && ++count > expected) throw FileFailure(ARCHIVE_ENTRY_SIZE)
                return value
            }

            override fun read(
                buffer: ByteArray,
                offset: Int,
                length: Int,
            ): Int {
                val read = super.read(buffer, offset, length)
                if (read > 0) {
                    count += read
                    if (count > expected) throw FileFailure(ARCHIVE_ENTRY_SIZE)
                }
                return read
            }
        }

    private fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val length = input.read(buffer)
            if (length < 0) break
            digest.update(buffer, 0, length)
        }
        return HexFormat.of().formatHex(digest.digest())
    }

    private fun location(
        sessionId: String,
        item: StagedImportItem,
    ): Path {
        val segments = ImportPaths.stored(item.path) ?: throw FileFailure(ITEM_UNREADABLE)
        val upload = upload(sessionId, create = false)
        var current = upload
        for (segment in segments) {
            current = current.resolve(segment)
            if (Files.isSymbolicLink(current)) throw FileFailure("SYMLINK_STORAGE_PATH")
        }
        if (!current.normalize().startsWith(upload)) throw FileFailure(ITEM_UNREADABLE)
        val attributes =
            try {
                Files.readAttributes(current, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: IOException) {
                throw FileFailure(ITEM_UNREADABLE)
            }
        if (attributes.isSymbolicLink || attributes.isOther || current.toRealPath() != current) throw FileFailure("SYMLINK_STORAGE_PATH")
        return current
    }

    private fun session(sessionId: String): Path {
        if (!sessionId.matches(SESSION_ID)) throw ChapterImportFailure(ChapterImportFailure.SESSION_NOT_FOUND)
        return root.resolve(sessionId)
    }

    private fun upload(
        sessionId: String,
        create: Boolean,
    ): Path {
        val folder = session(sessionId).resolve("upload")
        rejectLinkedDirectory(folder.parent, root)
        rejectLinkedDirectory(folder, root)
        if (create) Files.createDirectories(folder)
        return folder
    }

    /** The path of [path] below [upload] as it was received; only called for entries [items] decoded. */
    private fun relative(
        upload: Path,
        path: Path,
    ): String = upload.relativize(path).joinToString("/") { checkNotNull(ImportPaths.decode(it.toString())) }

    /** Refuses an existing path below [base] that is a link, a junction or not where it claims to be. */
    private fun rejectLinkedDirectory(
        path: Path,
        base: Path,
    ) {
        if (!Files.exists(path, NOFOLLOW_LINKS)) return
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (attributes.isSymbolicLink || attributes.isOther || !path.toRealPath().startsWith(base) || path.toRealPath() != path) {
            throw FileFailure("SYMLINK_STORAGE_PATH")
        }
    }

    private fun rejectLinks(path: Path) {
        var current: Path? = path
        while (current != null) {
            if (Files.isSymbolicLink(current)) throw FileFailure("SYMLINK_STORAGE_PATH")
            current = current.parent
        }
    }

    companion object {
        const val NO_IMAGES = "NO_IMAGES"
        const val INVALID_IMAGE = "INVALID_IMAGE_BYTES"
        const val ITEM_UNREADABLE = "ITEM_UNREADABLE"
        const val ARCHIVE_UNREADABLE = "ARCHIVE_UNREADABLE"
        const val ARCHIVE_UNSAFE_ENTRY = "ARCHIVE_UNSAFE_ENTRY"
        const val ARCHIVE_TOO_MANY_ENTRIES = "ARCHIVE_TOO_MANY_ENTRIES"
        const val ARCHIVE_TOO_LARGE = "ARCHIVE_TOO_LARGE"
        const val ARCHIVE_COMPRESSION_RATIO = "ARCHIVE_COMPRESSION_RATIO"
        const val ARCHIVE_ENTRY_SIZE = "ARCHIVE_ENTRY_SIZE"
        private const val PARTIAL = ".part"
        private const val MAX_TEXT = 512
        private val SESSION_ID = Regex("[0-9a-f-]{36}")
    }
}
