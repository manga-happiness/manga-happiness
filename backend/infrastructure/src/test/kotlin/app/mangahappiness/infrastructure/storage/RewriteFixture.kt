package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.ContainerConversionResult
import app.mangahappiness.application.models.OutputImage
import app.mangahappiness.application.models.OutputRewriteDecision
import app.mangahappiness.application.models.OutputRewriteEntry
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.ports.OutputEntryTransformation
import app.mangahappiness.application.services.DownloadService
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * Downloaded chapters with real outputs (promoted by [LocalChapterProcessor], with `ComicInfo.xml`)
 * and the pieces to rewrite and inspect them, for the output rewrite tests.
 */
internal class RewriteFixture(
    directory: Path,
) {
    val database = PersistenceFixture(directory.resolve("business.sqlite")).also { it.installFixtureSource("source") }
    val repository = BusinessRepositories(database)
    val downloads: Path = directory.resolve("downloads")
    private val files = LocalDownloadFiles(downloads.resolve("staging"))
    val guard = MemoryDownloadedChapterGuard()

    /** A downloaded chapter [chapterId] of PNG pages of work [mangaId], as a folder or a CBZ. */
    fun download(
        chapterId: String,
        cbz: Boolean,
        pages: Int = 3,
        mangaId: String = "manga",
    ): DownloadedChapter {
        repository.saveSettings(DownloadSettings(saveAsCbz = cbz, splitTallImages = false))

        fun reference(id: String) = SourceReference("source", id, """{"id":"$id"}""")
        val manga = Manga(reference(mangaId), "Title")
        val chapter = Chapter(reference(chapterId), manga.reference.id, "Chapter $chapterId")
        val job =
            DownloadService(repository, repository, repository)
                .submit(manga, listOf(chapter), sourceRevision = "fixture-a")
                .single()
        repository.replacePages(
            job.id,
            (0 until pages).map { index ->
                val page =
                    DownloadPage(job.id, "$chapterId:$index", index, reference("$chapterId:$index"), operationId = "op-$chapterId-$index")
                val bytes = TestImages.png(20, 20 + index, seed = index + 1)
                val stored = files.receive(page, SourceImage("image/png", bytes.size.toLong(), ByteArrayInputStream(bytes))) { false }
                page.copy(
                    status = PageStatus.COMPLETE,
                    fileName = stored.fileName,
                    bytes = stored.bytes,
                    contentType = stored.contentType,
                    checksum = stored.checksum,
                )
            },
        )
        val output =
            LocalChapterProcessor(
                downloads,
                files,
                testTransformer(),
                testWriter(),
            ).process(job, repository.pages(job.id)) { false }
        check(repository.updateJob(job.copy(status = JobStatus.COMPLETED)))
        return repository.downloadedBy(checkNotNull(repository.job(job.id)), output.path)
    }

    /**
     * A rewriter on [root] sharing this fixture's guard; [archiveEntry] sees each file written into a
     * new output and [reached] each step of the swap.
     */
    fun rewriter(
        root: Path = downloads,
        records: (String) -> DownloadedChapter? = repository::downloaded,
        archiveEntry: (String) -> Unit = {},
        reached: (RewriteStep) -> Unit = {},
    ) = ChapterOutputRewriter(root, guard, records, archiveEntry, reached)

    /**
     * Converts [chapter] to the other container with [rewriter], committing through the conditional
     * update of the store (as the container operation does) unless another [commit] is given.
     */
    fun convert(
        chapter: DownloadedChapter,
        rewriter: ChapterOutputRewriter = rewriter(),
        progress: (Int, Int) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
        commit: (String, Long) -> Boolean = { path, bytes ->
            repository.relocated(chapter.id, chapter.relativePath, path, other(chapter), bytes)
        },
    ): ContainerConversionResult = rewriter.convertContainer(chapter, other(chapter), progress, cancelled, commit)

    /** Where [chapter]'s output goes in the other container: the same name with `.cbz` added or removed. */
    fun counterpart(chapter: DownloadedChapter): String =
        if (chapter.cbz) chapter.relativePath.removeSuffix(".cbz") else "${chapter.relativePath}.cbz"

    fun output(
        chapter: DownloadedChapter,
        root: Path = downloads,
    ): Path = root.resolve(chapter.relativePath)

    /** Every byte of [chapter]'s output: the archive, or each file of the folder by name. */
    fun snapshot(
        chapter: DownloadedChapter,
        root: Path = downloads,
    ): Map<String, List<Byte>> {
        val output = output(chapter, root)
        if (chapter.cbz) return mapOf("" to Files.readAllBytes(output).toList())
        return Files.list(output).use { list -> list.toList().associate { it.fileName.toString() to Files.readAllBytes(it).toList() } }
    }

    /** The bytes of [name] inside [chapter]'s output. */
    fun bytes(
        chapter: DownloadedChapter,
        name: String,
        root: Path = downloads,
    ): ByteArray {
        val output = output(chapter, root)
        if (!chapter.cbz) return Files.readAllBytes(output.resolve(name))
        return ZipFile(output.toFile()).use { zip -> zip.getInputStream(zip.getEntry(name)).readAllBytes() }
    }

    fun manifest(
        chapter: DownloadedChapter,
        root: Path = downloads,
    ): JsonObject = JsonValues.parse(bytes(chapter, "manifest.json", root).toString(Charsets.UTF_8)) as JsonObject

    /** The files of [chapter]'s output: the archive's entries in order, or the folder's names sorted. */
    fun names(
        chapter: DownloadedChapter,
        root: Path = downloads,
    ): List<String> {
        val output = output(chapter, root)
        if (!chapter.cbz) return Files.list(output).use { list -> list.toList().map { it.fileName.toString() }.sorted() }
        return ZipFile(output.toFile()).use { zip ->
            zip
                .entries()
                .asSequence()
                .map { it.name }
                .toList()
        }
    }

    /** The images the reader serves from [chapter]'s output under [root], or null when it is not served. */
    fun served(
        chapter: DownloadedChapter,
        root: Path = downloads,
    ): List<OutputImage>? = LocalChapterOutputReader(root).images(chapter)

    /** What is left in `.processing` under [root] by rewrites (and old identity copies). */
    fun leftovers(root: Path = downloads): List<String> {
        val processing = root.resolve(".processing")
        if (!Files.isDirectory(processing, NOFOLLOW_LINKS)) return emptyList()
        return Files.list(processing).use { list ->
            list
                .toList()
                .map { it.fileName.toString() }
                .filter { it.startsWith("rewrite-") || it.startsWith("identity-") }
        }
    }

    /** A copy of the whole download folder at this instant, as a process stopped now would leave it. */
    fun stop(target: Path): Path {
        Files.walk(downloads).use { paths ->
            paths.toList().forEach { path ->
                val copy = target.resolve(downloads.relativize(path).toString())
                if (Files.isDirectory(path, NOFOLLOW_LINKS)) Files.createDirectories(copy) else Files.copy(path, copy)
            }
        }
        return target
    }

    companion object {
        /** The container [chapter] is not in. */
        fun other(chapter: DownloadedChapter): OutputFormat = if (chapter.cbz) OutputFormat.FOLDER else OutputFormat.CBZ

        /** Replaces each PNG image with a JPEG (header only) of the same size and keeps the others; [before] sees each image first. */
        fun toJpeg(before: (OutputRewriteEntry) -> Unit = {}) =
            OutputEntryTransformation { entry, input, scratch, _ ->
                before(entry)
                val head = Files.newInputStream(input).use { it.readNBytes(ImageHeaders.HEADER_LIMIT) }
                if (ImageHeaders.detect(head) != "png") {
                    OutputRewriteDecision.Keep
                } else {
                    val (width, height) = checkNotNull(ImageHeaders.dimensions(head))
                    val target = scratch.resolve("${entry.stem}.jpg")
                    Files.write(target, TestImages.jpegHeader(width, height))
                    OutputRewriteDecision.Replace(target, ImageFormat.JPEG)
                }
            }

        /** Waits until [condition] holds, failing after five seconds. */
        fun eventually(condition: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!condition()) {
                check(System.nanoTime() < deadline) { "condition not reached" }
                Thread.sleep(5)
            }
        }
    }
}
