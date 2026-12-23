package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.ChapterFolders
import app.mangahappiness.application.ChapterProcessor
import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.SourceDownloadCleanup
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.ChapterConversionOrigin.SAVE
import app.mangahappiness.application.models.ChapterConversionTally
import app.mangahappiness.application.models.ChapterMetadata
import app.mangahappiness.application.models.ChapterOutput
import app.mangahappiness.application.models.ImageWriteResult
import app.mangahappiness.application.services.ChapterConversionLog
import app.mangahappiness.application.services.ImageEncodingWriter
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.download.OutputPlace
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.services.OutputLayoutBusinessService
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.WRITE

/**
 * Builds privately, validates all entries, then atomically promotes one complete chapter. A CBZ is
 * written by the shared [ChapterArchiveWriter], and the place of the output ([ChapterOutputFiles.place])
 * and the manifest `options` ([ManifestOptions]) follow the shared rules. Existing outputs are
 * rewritten only by [ChapterOutputRewriter], which shares the same writer and validation.
 *
 * With a conversion in the job's [OutputOptions.imageEncoding], the chapter is converted before its
 * promotion, only from the real formats of its [OutputOptions.imageSourceFormats]: split parts are
 * written in it by the [transformer], and every page kept whole goes through the [writer], the
 * routine the maintenance conversion shares. The conversion of the whole
 * pages is all or nothing: when one fails (anything but a cancellation), the work folder is removed,
 * the chapter's `WARN` line is written to [log] and the chapter is built again without a conversion,
 * with the warning [CONVERSION_FAILED]; nothing partially converted is promoted. A converted chapter
 * gets one `INFO` line once promoted, when an image changed. The manifest records no encoding.
 */
class LocalChapterProcessor(
    path: Path,
    private val originals: LocalDownloadFiles,
    private val transformer: ImageTransformer,
    private val writer: ImageEncodingWriter,
    private val log: WorkLog = WorkLog.NONE,
    /** The recorded folder of a job's work, where the cleanup looks for what the job promoted. */
    private val folders: (DownloadJob) -> String? = { null },
    archiveEntry: (String) -> Unit = {},
) : ChapterProcessor,
    SourceDownloadCleanup {
    private val files = ChapterOutputFiles(path)
    private val root: Path = files.root
    private val archives = ChapterArchiveWriter(files, archiveEntry)

    override fun process(
        job: DownloadJob,
        pages: List<DownloadPage>,
        metadata: ChapterMetadata,
        folder: String,
        cancelled: () -> Boolean,
    ): ChapterOutput {
        require(job.id.matches(ChapterOutputFiles.ID))
        if (pages.isEmpty() || pages.map { it.index } != pages.indices.toList() ||
            pages.any { it.status != PageStatus.COMPLETE || !originals.verify(it) }
        ) {
            throw FileFailure("INVALID_STAGED_PAGE")
        }
        val sourceChecksums = pages.map { it.checksum!! }
        val expected = ExpectedOutput(job.id, ManifestIdentity.of(job), job.options.saveAsCbz, job.options, sourceChecksums)
        val destination = destination(job, folder)
        files.rejectLinks(destination)
        takeFromPreviousLayout(job, destination)
        if (Files.exists(destination, NOFOLLOW_LINKS)) {
            return files.validate(destination, expected).output.copy(bytes = files.size(destination), series = metadata.series)
        }
        val format = job.options.imageEncoding.format ?: return build(job, pages, metadata, expected, destination, null, cancelled)
        val tally = ChapterConversionTally()
        val converted =
            try {
                build(job, pages, metadata, expected, destination, tally, cancelled)
            } catch (failure: ConversionFailure) {
                log.warn(ChapterConversionLog.failed(SAVE, job.id, job.mangaTitle, job.chapterName, format, failure.code))
                val unconverted = job.copy(options = job.options.withoutConversion())
                return build(unconverted, pages, metadata, expected, destination, null, cancelled, "$CONVERSION_FAILED: ${failure.code}")
            }
        ChapterConversionLog.converted(SAVE, job.id, job.mangaTitle, job.chapterName, format, tally)?.let(log::info)
        return converted
    }

    /**
     * Builds the output of [job] in its work folder and promotes it to [destination]; with a [tally],
     * converts the whole pages to the job's encoding, counting every image, and throws
     * [ConversionFailure] when one cannot be written. [warning] opens the output's warnings.
     */
    private fun build(
        job: DownloadJob,
        pages: List<DownloadPage>,
        metadata: ChapterMetadata,
        expected: ExpectedOutput,
        destination: Path,
        tally: ChapterConversionTally?,
        cancelled: () -> Boolean,
        warning: String? = null,
    ): ChapterOutput {
        val sourceChecksums = pages.map { it.checksum!! }
        val work = files.owned("${ChapterOutputFiles.PROCESSING}/${job.id}")
        files.removeWork(work)
        Files.createDirectories(work)
        val images = work.resolve("images").also { Files.createDirectory(it) }
        val scratch = work.resolve("scratch").also { Files.createDirectory(it) }
        val partial = destination.resolveSibling("${destination.fileName}.part")
        try {
            val entries = mutableListOf<ManifestFile>()
            val warnings = listOfNotNull(warning).toMutableList()
            for (page in pages) {
                files.checkCancellation(cancelled)
                val original = originals.resolve(page)
                val transformed = transformer.transform(original, images, page.index, job.options, cancelled)
                transformed.warning?.let { warnings += "page ${page.index + 1}: $it" }
                val written =
                    if (tally == null) transformed.files else convert(original, transformed, images, scratch, job, tally, cancelled)
                for ((part, file) in written.withIndex()) {
                    if (entries.size >= ChapterOutputFiles.MAX_FILES) throw FileFailure("OUTPUT_FILE_LIMIT")
                    entries.add(
                        ManifestFile(
                            page.index,
                            part,
                            file.fileName.toString(),
                            Files.size(file),
                            files.digest(Files.newInputStream(file)),
                        ),
                    )
                    FileChannel.open(file, WRITE).use { it.force(true) }
                }
            }
            files.checkCancellation(cancelled)
            val comicInfo = ComicInfoWriter.write(metadata, entries.size)
            val comicInfoPath = images.resolve(ComicInfoWriter.NAME)
            Files.write(comicInfoPath, comicInfo)
            FileChannel.open(comicInfoPath, WRITE).use { it.force(true) }
            val metadataEntry = ComicInfoEntry.of(comicInfo)
            val manifest =
                ChapterOutputFiles.bytes(
                    JsonObject(
                        linkedMapOf(
                            "version" to JsonPrimitive(1),
                            ManifestIdentity.DOWNLOAD_ID to JsonPrimitive(job.id),
                            ManifestIdentity.FIELD to ManifestIdentity.element(ManifestIdentity.of(job)),
                            "sourcePageCount" to JsonPrimitive(pages.size),
                            "outputFileCount" to JsonPrimitive(entries.size),
                            ManifestOptions.FIELD to ManifestOptions.element(job.options),
                            "sourceChecksums" to JsonValues.element(sourceChecksums),
                            "files" to JsonArray(entries.map(::entryFields)),
                            "metadata" to metadataEntry.manifestField(),
                            "warnings" to JsonValues.element(warnings),
                        ),
                    ),
                )
            if (manifest.size > ChapterOutputFiles.MANIFEST_LIMIT) throw FileFailure("OUTPUT_MANIFEST_LIMIT")
            Files.write(images.resolve(ChapterOutputFiles.MANIFEST), manifest)
            FileChannel.open(images.resolve(ChapterOutputFiles.MANIFEST), WRITE).use { it.force(true) }
            files.checkCancellation(cancelled)
            Files.createDirectories(destination.parent)
            files.rejectLinks(destination.parent)
            if (job.options.saveAsCbz) {
                files.rejectLinks(partial)
                Files.deleteIfExists(partial)
                archives.write(partial, metadataEntry, cancelled) {
                    for (name in ComicInfoEntry.expectedNames(entries.map { it.name }, metadataEntry)) {
                        copy(name) { Files.newInputStream(images.resolve(name)) }
                    }
                }
                files.validate(partial, expected)
                files.checkCancellation(cancelled)
                Files.move(partial, destination, ATOMIC_MOVE)
            } else {
                files.validate(images, expected)
                files.checkCancellation(cancelled)
                Files.move(images, destination, ATOMIC_MOVE)
            }
            return ChapterOutput(
                files.relative(destination),
                pages.size,
                entries.size,
                warnings.takeIf { it.isNotEmpty() }?.joinToString("; "),
                files.size(destination),
                metadata.series,
            )
        } finally {
            files.rejectLinks(partial)
            Files.deleteIfExists(partial)
            files.removeWork(work)
        }
    }

    /**
     * The files of the received page [original] once converted for [job]'s encoding, counted in
     * [tally]: split parts were already written in it by the transformer; a page kept whole goes
     * through the [writer], whose image replaces the copy under the same name with its own extension;
     * a page kept by a fallback stays as it was received.
     */
    private fun convert(
        original: Path,
        transformed: TransformedPage,
        images: Path,
        scratch: Path,
        job: DownloadJob,
        tally: ChapterConversionTally,
        cancelled: () -> Boolean,
    ): List<Path> {
        val before = Files.size(original)
        if (transformed.split) {
            val format = job.options.imageEncoding.format
            val converted = transformed.files.count { ImageFormat.ofExtension(it.extension()) == format }
            tally.parts(before, converted, transformed.files.size - converted, transformed.files.sumOf(Files::size))
            return transformed.files
        }
        val copy = transformed.files.single()
        if (!transformed.whole) {
            tally.kept(before)
            return transformed.files
        }
        val result =
            try {
                writer.write(
                    copy,
                    scratch,
                    copy.fileName.toString().substringBeforeLast('.'),
                    job.options.imageTarget,
                    cancelled,
                )
            } catch (failure: Exception) {
                if (failure is FileFailure && failure.code == CANCELLED) throw failure
                // A failure caused by a cancellation stays a cancellation, never a fallback.
                files.checkCancellation(cancelled)
                throw ConversionFailure(code(failure))
            }
        return when (result) {
            ImageWriteResult.Kept -> {
                tally.kept(before)
                listOf(copy)
            }

            is ImageWriteResult.Written -> {
                val placed = images.resolve(result.file.fileName.toString())
                Files.delete(copy)
                Files.move(result.file, placed)
                tally.written(result.reason, before, result.bytes)
                listOf(placed)
            }
        }
    }

    private fun Path.extension(): String = fileName.toString().substringAfterLast('.')

    private fun code(failure: Exception): String =
        when (failure) {
            is FileFailure -> failure.code
            is ImageEngineFailure -> failure.code
            is IOException, is UncheckedIOException -> STORAGE_UNAVAILABLE
            else -> CONVERSION_FAILED_CODE
        }

    /** A whole page of a chapter could not be converted: the chapter is built again without a conversion. */
    private class ConversionFailure(
        val code: String,
    ) : RuntimeException(code)

    override fun clean(job: DownloadJob) {
        if (job.status != JobStatus.CANCELLED ||
            job.errorCode != "SOURCE_UNINSTALLED"
        ) {
            throw FileFailure("CLEANUP_NOT_AUTHORIZED")
        }
        cleanForLibraryRemoval(job)
    }

    /**
     * Deletes the output [job] promoted (when its manifest names the job) and the job's unfinished
     * files. The removal of a work holds the job's `DownloadedChapterGuard` around this call, since
     * the output may be the one of a downloaded chapter a rewrite is about to swap.
     */
    fun cleanForLibraryRemoval(job: DownloadJob) {
        if (!job.status.terminal) throw FileFailure("CLEANUP_NOT_AUTHORIZED")
        if (!job.id.matches(ChapterOutputFiles.ID)) throw FileFailure("INVALID_STORAGE_ID")
        for (folder in setOfNotNull(folders(job), ChapterFolders.unregistered(job), legacyFolder(job))) {
            val destination = destination(job, folder)
            files.rejectLinks(destination)
            if (Files.exists(destination, NOFOLLOW_LINKS)) {
                val manifest = files.readManifest(destination, job.options.saveAsCbz)
                if (ManifestIdentity.downloadId(manifest) != job.id ||
                    !ComicInfoEntry.verify(destination, job.options.saveAsCbz, ComicInfoEntry.declared(manifest))
                ) {
                    throw FileFailure("OUTPUT_CONFLICT")
                }
                OwnedDownloadTree(root).delete(destination)
            }
            OwnedDownloadTree(root).delete(destination.resolveSibling("${destination.fileName}.part"))
        }
        OwnedDownloadTree(root).delete(files.owned("${ChapterOutputFiles.PROCESSING}/${job.id}"))
        originals.removeJob(job.id)
    }

    /**
     * Deletes the output an interrupted adoption promoted for [jobId] before its downloaded chapter
     * was recorded: only entries of the processor's layout named for that id (`chapter-…-<id>`, its
     * `.cbz` and `.part`) whose manifest, when they have one, names it, and its processing folder. The
     * caller checks first that no downloaded chapter has that id.
     */
    fun discardUnregistered(jobId: String) {
        if (!jobId.matches(ChapterOutputFiles.ID)) throw FileFailure("INVALID_STORAGE_ID")
        val tree = OwnedDownloadTree(root)
        val library = root.resolve("library")
        if (Files.isDirectory(library, NOFOLLOW_LINKS) && !Files.isSymbolicLink(library)) {
            val works = Files.newDirectoryStream(library).use { it.toList() }
            for (work in works) {
                if (!OutputLayoutBusinessService.isFolder(work.fileName.toString()) || !Files.isDirectory(work, NOFOLLOW_LINKS)) continue
                val outputs =
                    Files.newDirectoryStream(work).use { entries ->
                        entries.filter { entry ->
                            val name = entry.fileName.toString()
                            name.startsWith("chapter-") &&
                                (name.endsWith("-$jobId") || name.endsWith("-$jobId.cbz") || name.endsWith("-$jobId.cbz.part"))
                        }
                    }
                for (output in outputs) {
                    val name = output.fileName.toString()
                    if (!name.endsWith(".part")) {
                        val manifest = runCatching { files.readManifest(output, name.endsWith(".cbz")) }.getOrNull()
                        if (manifest != null &&
                            (
                                ManifestIdentity.downloadId(manifest) != jobId ||
                                    !ComicInfoEntry.verify(output, name.endsWith(".cbz"), ComicInfoEntry.declared(manifest))
                            )
                        ) {
                            continue
                        }
                    }
                    tree.delete(output)
                }
            }
        }
        tree.delete(files.owned("${ChapterOutputFiles.PROCESSING}/$jobId"))
    }

    /** One manifest `files` item, with the field names of [ManifestFile]. */
    private fun entryFields(value: ManifestFile) =
        JsonObject(
            linkedMapOf(
                "page" to JsonPrimitive(value.page),
                "part" to JsonPrimitive(value.part),
                "name" to JsonPrimitive(value.name),
                "bytes" to JsonPrimitive(value.bytes),
                "checksum" to JsonPrimitive(value.checksum),
            ),
        )

    /** Where the final output of [job] is promoted in the work folder [folder]. */
    private fun destination(
        job: DownloadJob,
        folder: String,
    ): Path {
        val output = OutputLayoutBusinessService.output(job.chapterName, job.id, job.options.saveAsCbz)
        val place = OutputPlace(folder, output).relativePath
        return files.owned(OutputLayoutBusinessService.place(place)?.relativePath ?: throw FileFailure("INVALID_OUTPUT_PATH"))
    }

    private fun legacyFolder(job: DownloadJob): String = OutputLayoutBusinessService.legacyFolder(job.mangaTitle, job.sourceId)

    /**
     * Moves to [destination] the output an earlier version promoted for [job] in its own layout and
     * did not record before it stopped, so the chapter is not built again nor left in two folders.
     */
    private fun takeFromPreviousLayout(
        job: DownloadJob,
        destination: Path,
    ) {
        val previous = destination(job, legacyFolder(job))
        if (previous == destination || Files.exists(destination, NOFOLLOW_LINKS) || !Files.exists(previous, NOFOLLOW_LINKS)) return
        files.rejectLinks(previous)
        if (runCatching { ManifestIdentity.downloadId(files.readManifest(previous, job.options.saveAsCbz)) }.getOrNull() != job.id) return
        Files.createDirectories(destination.parent)
        files.rejectLinks(destination.parent)
        Files.move(previous, destination, ATOMIC_MOVE)
    }

    companion object {
        /** The warning of a chapter saved unconverted because a page could not be converted, followed by the code. */
        const val CONVERSION_FAILED = "IMAGE_CONVERSION_FAILED"

        private const val CANCELLED = "CANCELLED"

        /** A page could not be read or written (a full disk, a file in use). */
        private const val STORAGE_UNAVAILABLE = "STORAGE_UNAVAILABLE"

        /** Anything else that failed a page's conversion. */
        private const val CONVERSION_FAILED_CODE = "CONVERSION_FAILED"
    }
}
