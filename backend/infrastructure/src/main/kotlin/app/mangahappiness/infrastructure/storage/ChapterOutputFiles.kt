package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.ChapterOutput
import app.mangahappiness.domain.services.OutputLayoutBusinessService
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * The final outputs under the download root, shared by the processor that promotes them and the
 * rewriter that replaces them: the places of the output layout, the one validation of an output
 * against its manifest, and the private work folders under `staging/.processing/`. Nothing here follows a
 * link or reaches outside the root.
 */
internal class ChapterOutputFiles(
    path: Path,
) {
    /** The download root, resolved once without links. */
    val root: Path

    init {
        val absolute = path.toAbsolutePath().normalize()
        rejectLinks(absolute)
        Files.createDirectories(absolute)
        root = absolute.toRealPath(NOFOLLOW_LINKS)
    }

    /** [relative] under the root, refusing the root itself, a way out of it and a link on the way. */
    fun owned(relative: String): Path {
        val path = root.resolve(relative).normalize()
        if (path == root || !path.startsWith(root)) throw FileFailure("INVALID_OUTPUT_PATH")
        rejectLinks(path)
        return path
    }

    /**
     * The output at [relativePath] of downloaded chapter [id]: a path of the output layout
     * (`OutputLayoutBusinessService`, `.cbz` exactly for a CBZ) under the root, never through a link.
     */
    fun output(
        relativePath: String,
        id: String,
        cbz: Boolean,
    ): Path {
        val place = OutputLayoutBusinessService.place(relativePath, id, cbz) ?: throw FileFailure("INVALID_OUTPUT_PATH")
        return owned(place.relativePath)
    }

    /**
     * The relative path of the other container of the output at [relativePath] of downloaded chapter
     * [id], a CBZ when [cbz] or a folder otherwise: the same name with `.cbz` added or removed
     * ([place]). Both paths are checked against the output layout ([output]), so a path outside it,
     * or of the other format, is refused with `INVALID_OUTPUT_PATH`.
     */
    fun counterpart(
        relativePath: String,
        id: String,
        cbz: Boolean,
    ): String {
        val current = output(relativePath, id, cbz)
        val folder = if (cbz) current.resolveSibling(current.fileName.toString().removeSuffix(CBZ_SUFFIX)) else current
        return relative(output(relative(place(folder, !cbz)), id, !cbz))
    }

    /** [path] under the root, with `/` separators. */
    fun relative(path: Path): String = root.relativize(path).joinToString("/")

    /** Bytes of the regular files of an output (the archive, or the folder's files). */
    fun size(path: Path): Long =
        if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
            Files.list(path).use { files -> files.mapToLong { if (Files.isRegularFile(it, NOFOLLOW_LINKS)) Files.size(it) else 0 }.sum() }
        } else {
            Files.size(path)
        }

    /** The manifest bytes of the output at [path] (at most [MANIFEST_LIMIT]). */
    fun manifestBytes(
        path: Path,
        cbz: Boolean,
    ): ByteArray {
        rejectLinks(path)
        val bytes =
            if (cbz) {
                ZipFile(path.toFile()).use { zip ->
                    val entry = zip.getEntry(MANIFEST) ?: throw FileFailure("INVALID_OUTPUT_MANIFEST")
                    zip.getInputStream(entry).use { it.readNBytes(MANIFEST_LIMIT + 1) }
                }
            } else {
                val file = path.resolve(MANIFEST)
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw FileFailure("INVALID_OUTPUT_MANIFEST")
                Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(MANIFEST_LIMIT + 1) }
            }
        if (bytes.size > MANIFEST_LIMIT) throw FileFailure("OUTPUT_MANIFEST_LIMIT")
        return bytes
    }

    /** The manifest of the output at [path] as an object, without validating the output. */
    fun readManifest(
        path: Path,
        cbz: Boolean,
    ): JsonObject {
        val bytes = manifestBytes(path, cbz)
        return runCatching { JsonValues.parse(bytes.toString(Charsets.UTF_8)) }.getOrNull() as? JsonObject
            ?: throw FileFailure("INVALID_OUTPUT_MANIFEST")
    }

    /**
     * Validates the output at [path] (a folder, or a CBZ when [ExpectedOutput.cbz]) against its own
     * manifest, or against [manifest] instead of the one it holds: the manifest names [expected]'s
     * downloaded chapter and agrees with its identity, format and, when given, options and source
     * checksums; the output holds exactly the files the manifest lists (in order in a CBZ, with the
     * declared `ComicInfo.xml` and the manifest last), each with its declared size and checksum. The
     * same validation runs at promotion and before an output is rewritten or swapped.
     */
    fun validate(
        path: Path,
        expected: ExpectedOutput,
        manifest: ByteArray? = null,
    ): ValidatedOutput {
        rejectLinks(path)
        if (expected.cbz) {
            ZipFile(path.toFile()).use { zip ->
                val entry = zip.getEntry(MANIFEST) ?: throw FileFailure("INVALID_OUTPUT_MANIFEST")
                val bytes = manifest ?: zip.getInputStream(entry).use { bounded(it) }
                val value = parse(bytes, expected)
                val files = entries(value)
                val metadata = ComicInfoEntry.declared(value)
                if (zip
                        .entries()
                        .asSequence()
                        .map { it.name }
                        .toList() !=
                    ComicInfoEntry.expectedNames(files.map { it.name }, metadata)
                ) {
                    throw FileFailure("INVALID_OUTPUT_ORDER")
                }
                if (!ComicInfoEntry.verify(zip, metadata)) throw FileFailure("INVALID_OUTPUT_FILE")
                for (file in files) {
                    val stored = zip.getEntry(file.name) ?: throw FileFailure("MISSING_OUTPUT_FILE")
                    if (stored.size != file.bytes ||
                        digest(zip.getInputStream(stored), file.bytes) != file.checksum
                    ) {
                        throw FileFailure("INVALID_OUTPUT_FILE")
                    }
                }
                return ValidatedOutput(bytes, value, files, result(path, value))
            }
        }
        val bytes = manifest ?: Files.newInputStream(path.resolve(MANIFEST), NOFOLLOW_LINKS).use { bounded(it) }
        val value = parse(bytes, expected)
        val files = entries(value)
        val metadata = ComicInfoEntry.declared(value)
        val names = Files.list(path).use { it.map { file -> file.fileName.toString() }.toList().toSet() }
        if (names != ComicInfoEntry.expectedNames(files.map { it.name }, metadata).toSet()) throw FileFailure("INVALID_OUTPUT_FILES")
        if (!ComicInfoEntry.verify(path, metadata)) throw FileFailure("INVALID_OUTPUT_FILE")
        for (file in files) {
            val stored = path.resolve(file.name)
            rejectLinks(stored)
            if (!Files.isRegularFile(stored, NOFOLLOW_LINKS) || Files.size(stored) != file.bytes ||
                digest(Files.newInputStream(stored, NOFOLLOW_LINKS), file.bytes) != file.checksum
            ) {
                throw FileFailure("INVALID_OUTPUT_FILE")
            }
        }
        return ValidatedOutput(bytes, value, files, result(path, value))
    }

    /** The bytes of [input], refusing more than [MANIFEST_LIMIT]. */
    private fun bounded(input: InputStream): ByteArray {
        val bytes = input.readNBytes(MANIFEST_LIMIT + 1)
        if (bytes.size > MANIFEST_LIMIT) throw FileFailure("OUTPUT_MANIFEST_LIMIT")
        return bytes
    }

    private fun parse(
        bytes: ByteArray,
        expected: ExpectedOutput,
    ): JsonObject {
        if (bytes.size > MANIFEST_LIMIT) throw FileFailure("OUTPUT_MANIFEST_LIMIT")
        val value = JsonValues.parse(bytes.toString(Charsets.UTF_8))
        val options = value.field("options")
        val checksums = value.field("sourceChecksums").elements().map(::scalar)
        val wanted = expected.options
        if (value.field("version").intValue() != 1 || ManifestIdentity.downloadId(value) != expected.id ||
            !ManifestIdentity.matches(value, expected.identity) ||
            (expected.sourceChecksums != null && checksums != expected.sourceChecksums) ||
            checksums.isEmpty() || value.field("sourcePageCount").intValue() != checksums.size ||
            !options.field("saveAsCbz").isFlag() || options.field("saveAsCbz").flagValue() != expected.cbz ||
            !options.field("splitTallImages").isFlag() ||
            (wanted != null && options.field("splitTallImages").flagValue() != wanted.splitTallImages) ||
            (wanted != null && options.field("splitTargetHeightPx").intValue() != wanted.splitTargetHeightPx)
        ) {
            throw FileFailure("OUTPUT_CONFLICT")
        }
        // A version 1 manifest is an object; anything else failed the checks above.
        return value as? JsonObject ?: throw FileFailure("OUTPUT_CONFLICT")
    }

    /** The `files` of [value], in order: names of the layout, sorted, distinct, one or more per source page. */
    fun entries(value: JsonElement): List<ManifestFile> {
        val files = value.field("files") as? JsonArray
        if (files == null || files.size !in 1..MAX_FILES) throw FileFailure("INVALID_OUTPUT_MANIFEST")
        val entries =
            files.map {
                ManifestFile(
                    it.field("page").intValue(),
                    it.field("part").intValue(),
                    scalar(it.field("name")),
                    it.field("bytes").longValue(),
                    scalar(it.field("checksum")),
                )
            }
        if (entries.any { !it.name.matches(FILE_NAME) || it.bytes <= 0 } ||
            entries.map { it.name }.distinct().size != entries.size || entries.map { it.name } != entries.map { it.name }.sorted() ||
            entries.size != value.field("outputFileCount").intValue() ||
            entries.map { it.page }.distinct() != (0 until value.field("sourcePageCount").intValue()).toList()
        ) {
            throw FileFailure("INVALID_OUTPUT_ORDER")
        }
        return entries
    }

    private fun result(
        path: Path,
        value: JsonElement,
    ): ChapterOutput =
        ChapterOutput(
            relative(path),
            value.field("sourcePageCount").intValue(),
            value.field("outputFileCount").intValue(),
            value
                .field("warnings")
                .elements()
                .map(::scalar)
                .takeIf { it.isNotEmpty() }
                ?.joinToString("; "),
        )

    /** The private work folder called [name], in its place and in the one earlier versions used. */
    fun works(name: String): List<Path> = listOf(PROCESSING, PREVIOUS_PROCESSING).map { owned("$it/$name") }

    /** Deletes the private work folder [path] (a direct child of `staging/.processing/`), refusing links. */
    fun removeWork(path: Path) {
        require(path.toAbsolutePath().normalize().startsWith(root) && path.parent == root.resolve(PROCESSING))
        rejectLinks(path)
        if (!Files.exists(path, NOFOLLOW_LINKS)) return
        Files.walkFileTree(
            path,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(
                    file: Path,
                    attributes: BasicFileAttributes,
                ): FileVisitResult {
                    rejectLinks(file)
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(
                    directory: Path,
                    error: java.io.IOException?,
                ): FileVisitResult {
                    if (error != null) throw error
                    Files.delete(directory)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }

    /** SHA-256 of [input] in lowercase hex; with [expected], refuses any other length. Closes [input]. */
    fun digest(
        input: InputStream,
        expected: Long? = null,
    ): String =
        input.use {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(BUFFER)
            var count = 0L
            while (true) {
                val length = it.read(buffer)
                if (length < 0) break
                count += length
                if (expected != null && count > expected) throw FileFailure("INVALID_OUTPUT_FILE")
                digest.update(buffer, 0, length)
            }
            if (expected != null && count != expected) throw FileFailure("INVALID_OUTPUT_FILE")
            digest.digest().joinToString("") { byte -> "%02x".format(byte) }
        }

    /** Copies [input] to [output], checking [cancelled] between buffers. */
    fun copy(
        input: InputStream,
        output: OutputStream,
        cancelled: () -> Boolean,
    ) {
        val buffer = ByteArray(BUFFER)
        while (true) {
            checkCancellation(cancelled)
            val length = input.read(buffer)
            if (length < 0) break
            output.write(buffer, 0, length)
        }
    }

    /** Throws `CANCELLED` when [cancelled] answers true or the thread was interrupted. */
    fun checkCancellation(cancelled: () -> Boolean) {
        if (cancelled() || Thread.currentThread().isInterrupted) throw FileFailure("CANCELLED")
    }

    /** Refuses [path] when it, or any folder above it, is a symbolic link. */
    fun rejectLinks(path: Path) {
        var current: Path? = path
        while (current != null) {
            if (Files.isSymbolicLink(current)) throw FileFailure("SYMLINK_OUTPUT_PATH")
            current = current.parent
        }
    }

    companion object {
        const val MANIFEST = "manifest.json"

        /**
         * Where outputs are built before they are promoted. Inside `staging/`, because the server may write only there
         * and in `library/`: the folder mounted for the downloads may belong to someone else.
         */
        const val PROCESSING = "staging/.processing"

        /** Where earlier versions built them; only what a stop left there is still settled. */
        const val PREVIOUS_PROCESSING = ".processing"
        const val MANIFEST_LIMIT = 32 * 1024 * 1024
        const val MAX_FILES = 100_000
        private const val BUFFER = 64 * 1024

        /** The ids that name outputs and work folders. */
        val ID = Regex("[A-Za-z0-9-]{1,128}")

        /** An image of an output: page and part, six digits each, and a known image extension. */
        val FILE_NAME = Regex("[0-9]{6}__[0-9]{6}\\.(jpg|png|webp|gif|avif)")

        private const val CBZ_SUFFIX = ".cbz"

        fun bytes(value: JsonElement): ByteArray = JsonValues.print(value).toByteArray(Charsets.UTF_8)

        /** Where the output of the chapter folder [folder] is: the folder itself, or the same name with `.cbz` for a CBZ. */
        fun place(
            folder: Path,
            cbz: Boolean,
        ): Path = if (cbz) folder.resolveSibling("${folder.fileName}$CBZ_SUFFIX") else folder
    }
}
