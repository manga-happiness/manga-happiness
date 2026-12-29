package app.mangahappiness.server.testing

import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A test library for the reading API: an installed source without a runner, library works and
 * completed downloads whose outputs are written exactly where and how the processor promotes them.
 */
internal class ReadingLibraryFixture(
    private val app: TestComponents,
    /** The download directory of [app], already resolved to its real path. */
    private val downloads: Path,
) {
    private var clock = 1_000L

    val library: LibraryRepository get() = app.get(LibraryRepository::class.java)

    val queue: QueueStore get() = app.get(QueueStore::class.java)

    val downloaded: DownloadedChapterStore get() = app.get(DownloadedChapterStore::class.java)

    /** The output of downloaded chapter [id] (the id of the job that produced it), under the download folder. */
    fun output(id: String): Path = downloads.resolve(checkNotNull(downloaded.downloaded(id)).relativePath)

    fun install() {
        val source =
            AvailableSource(
                SourceDescriptor(SOURCE, "Controlled test", "en-us", "1.0.0", emptyMap()),
                1,
                1,
                "a".repeat(64),
                1,
                true,
                null,
                false,
                SourcePackageReference("{}"),
            )
        app
            .get(SourceInstallationStore::class.java)
            .createInstallation(SourceInstallation(SOURCE, REVISION, SourceOriginKind.LOCAL_BUNDLED, null, null, source, 1))
    }

    fun snapshot(
        title: String,
        mangaId: String,
        chapters: List<Pair<String, String>>,
        releases: Map<String, String> = emptyMap(),
    ) = CatalogSnapshot(
        MangaDetails(
            Manga(SourceReference(SOURCE, mangaId, "{}"), title, null, "About $title", listOf("Action"), "ongoing"),
            chapters.map { (id, number) ->
                Chapter(SourceReference(SOURCE, id, "{}"), mangaId, "Chapter $number", number, uploadedAt = releases[id])
            },
            REVISION,
        ),
        10,
    )

    /**
     * Admits a download of the chapter and completes it with a verified folder or CBZ of two pages; returns their bytes.
     * The download is paused until then, so a running queue never takes it while its output is written.
     */
    fun complete(
        jobId: String,
        chapterId: String,
        cbz: Boolean,
        seed: Int = 0,
        mangaId: String = "manga",
        origin: JobOrigin = JobOrigin.MANUAL,
        status: JobStatus = JobStatus.COMPLETED,
        imageCount: Int = 2,
        /** The work folder under `library/` the output is written in. */
        workFolder: String = "manga-Work-0123abcd",
        /** The pages (file extension and bytes) written instead of [imageCount] generated PNGs. */
        pages: List<Pair<String, ByteArray>>? = null,
    ): List<ByteArray> {
        val submitted = submit(jobId, chapterId, mangaId, cbz, origin, JobStatus.PAUSED)
        val images =
            pages?.map { it.second }
                ?: List(imageCount) { index -> if (index % 2 == 0) png(30, 40, seed + index) else png(50, 20, seed + index) }
        val files = images.mapIndexed { page, bytes -> "%06d__000000.%s".format(page, pages?.get(page)?.first ?: "png") to bytes }
        val manifest =
            TestJson
                .write(
                    buildJsonObject {
                        put("version", 1)
                        put("downloadId", jobId)
                        put("sourcePageCount", images.size)
                        put("outputFileCount", images.size)
                        put(
                            "options",
                            buildJsonObject {
                                put("saveAsCbz", cbz)
                                put("splitTallImages", false)
                                put("splitTargetHeightPx", 100)
                            },
                        )
                        // The staged source pages are the images themselves (nothing was cut).
                        put("sourceChecksums", JsonArray(images.map { JsonPrimitive(sha256(it)) }))
                        put(
                            "files",
                            JsonArray(
                                files.mapIndexed { page, (name, bytes) ->
                                    buildJsonObject {
                                        put("page", page)
                                        put("part", 0)
                                        put("name", name)
                                        put("bytes", bytes.size)
                                        put("checksum", JsonPrimitive(sha256(bytes)))
                                    }
                                },
                            ),
                        )
                        put("warnings", JsonArray(emptyList()))
                    },
                ).encodeToByteArray()
        val folder = Files.createDirectories(downloads.resolve("library/$workFolder")).resolve("chapter-Chapter-$jobId")
        val output =
            if (cbz) {
                folder.resolveSibling("${folder.fileName}.cbz").also { archive ->
                    ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
                        (files + ("manifest.json" to manifest)).forEach { (name, bytes) ->
                            zip.putNextEntry(ZipEntry(name))
                            zip.write(bytes)
                            zip.closeEntry()
                        }
                    }
                }
            } else {
                Files.createDirectories(folder).also { directory ->
                    files.forEach { (name, bytes) -> Files.write(directory.resolve(name), bytes) }
                    Files.write(directory.resolve("manifest.json"), manifest)
                }
            }
        check(
            queue.updateJob(
                submitted.copy(
                    status = status,
                    sourcePageCount = images.size,
                    outputFileCount = images.size,
                    updatedAt = ++clock,
                ),
            ),
        )
        if (status == JobStatus.COMPLETED || status == JobStatus.COMPLETED_WITH_WARNING) {
            // The completion registers the downloaded chapter of the job, as the queue does.
            val job = checkNotNull(queue.job(jobId))
            downloaded.register(
                DownloadedChapter(
                    job.id,
                    job.libraryId,
                    job.chapterKey,
                    job.sourceId,
                    job.mangaId,
                    job.chapterId,
                    job.chapterNumber,
                    job.mangaTitle,
                    job.chapterName,
                    downloads.relativize(output).joinToString("/"),
                    OutputFormat.of(cbz),
                    images.size,
                    0,
                    DownloadOrigin.DOWNLOADED,
                    job.updatedAt,
                ),
            )
        }
        return images
    }

    fun submit(
        jobId: String,
        chapterId: String,
        mangaId: String = "manga",
        cbz: Boolean = true,
        origin: JobOrigin = JobOrigin.MANUAL,
        status: JobStatus = JobStatus.QUEUED,
    ): DownloadJob =
        queue.submit(
            DownloadJob(
                jobId,
                SOURCE,
                mangaId,
                chapterId,
                "Work",
                "Chapter",
                SourceReference(SOURCE, chapterId, "{}"),
                OutputOptions(cbz, false, 100),
                status = status,
                createdAt = ++clock,
                updatedAt = clock,
                sourceRevision = REVISION,
                origin = origin,
            ),
        )

    companion object {
        const val SOURCE = "test.kotlin"
        const val REVISION = "injected"

        fun png(
            width: Int,
            height: Int,
            seed: Int = 0,
        ): ByteArray = TestImages.png(width, height, seed)

        private fun sha256(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    }
}
