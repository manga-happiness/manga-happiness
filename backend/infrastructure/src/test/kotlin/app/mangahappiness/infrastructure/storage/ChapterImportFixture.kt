package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.ImportLimits
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.application.services.ChapterAdoptionService
import app.mangahappiness.application.services.ChapterImportService
import app.mangahappiness.application.services.DownloadService
import app.mangahappiness.application.services.OutputRemovalService
import app.mangahappiness.application.stores.ChapterImportStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.json.JsonValues
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Runs background work inline, so a test sees each analysis and confirmation finished when the call returns. */
internal class InlineExecutor : AbstractExecutorService() {
    private var shut = false

    override fun execute(command: Runnable) = command.run()

    override fun shutdown() {
        shut = true
    }

    override fun shutdownNow(): MutableList<Runnable> = mutableListOf<Runnable>().also { shut = true }

    override fun isShutdown() = shut

    override fun isTerminated() = shut

    override fun awaitTermination(
        timeout: Long,
        unit: TimeUnit,
    ) = true
}

/** Keeps background work until [runAll], so a test can change the queue before it runs. */
internal class ManualExecutor : AbstractExecutorService() {
    private val pending = ArrayDeque<Runnable>()
    private var shut = false

    override fun execute(command: Runnable) {
        pending.addLast(command)
    }

    /** Runs the kept work, and the work it adds, until none is left. */
    fun runAll() {
        while (pending.isNotEmpty()) pending.removeFirst().run()
    }

    override fun shutdown() {
        shut = true
    }

    override fun shutdownNow(): MutableList<Runnable> = pending.toMutableList().also { shut = true }

    override fun isShutdown() = shut

    override fun isTerminated() = shut

    override fun awaitTermination(
        timeout: Long,
        unit: TimeUnit,
    ) = true
}

/** A business volume, a download directory and the chapter import pieces wired as the server wires them. */
internal class ChapterImportFixture(
    directory: Path,
    archiveLimits: ImportArchiveLimits = ImportArchiveLimits(),
    val limits: ImportLimits = ImportLimits(),
    /** The image engine of the split and of the conversion. */
    engine: ImageEngine = FakeImageEngine(),
    /** The log of the processing, where a conversion writes its lines. */
    log: WorkLog = WorkLog.NONE,
) {
    val database = PersistenceFixture(directory.resolve("business.sqlite")).also { it.installFixtureSource("source") }
    val repository = BusinessRepositories(database)
    val downloads: Path = directory.resolve("downloads")
    val files = LocalDownloadFiles(downloads.resolve("staging"))
    val processor = LocalChapterProcessor(downloads, files, testTransformer(engine), testWriter(engine), log)
    val imports = LocalChapterImportFiles(downloads.resolve("staging/imports"), archiveLimits)
    val reader = LocalChapterOutputReader(downloads)
    val outputs = LocalChapterOutputStore(downloads)
    val port = LocalChapterOutputAdoption(imports, files, processor)

    /** The guard shared by the adoption and the removals, as in the server. */
    val guard = MemoryDownloadedChapterGuard()
    private val installations = database.bean<app.mangahappiness.application.stores.SourceInstallationStore>()
    val adoption =
        ChapterAdoptionService(repository, repository, port, reader, guard, sourceLanguage = { sourceId ->
            installations
                .installation(sourceId)
                ?.source
                ?.descriptor
                ?.language
        })

    /** Deletes the outputs recorded for removal, as the server's maintenance loop does after each commit. */
    val removals = OutputRemovalService(database.bean(), repository, outputs, guard)
    val store = database.bean<ChapterImportStore>()
    var clock = 1_000_000L

    /** The import service over [store]; by default the queue and the analysis run inline, so each call returns finished. */
    fun service(
        worker: java.util.concurrent.ExecutorService = InlineExecutor(),
        store: ChapterImportStore = this.store,
        changed: () -> Unit = {},
    ): ChapterImportService =
        ChapterImportService(
            store,
            imports,
            adoption,
            repository,
            reader,
            limits,
            now = { clock },
            worker = worker,
            analyzer = InlineExecutor(),
            usernames = { id ->
                database
                    .bean<UserStore>()
                    .user(id)
                    ?.username
                    ?.value
            },
            changed = changed,
        )

    fun user(
        name: String,
        role: UserRole = UserRole.CURATOR,
    ): String {
        val user = User(UUID.randomUUID().toString(), Username.parse(name), role, false, 1, 1, 1)
        database.bean<UserStore>().create(user, "hash")
        return user.id
    }

    fun chapter(
        id: String,
        number: String,
        name: String = "Capítulo $number",
        mangaId: String = "manga",
    ) = Chapter(SourceReference("source", id, """{"id":"$id"}"""), mangaId, name, number)

    /** Adds a library work with the given chapters (newest first, as sources list them). */
    fun work(
        title: String,
        mangaId: String,
        chapters: List<Chapter>,
        status: String? = null,
    ): LibraryEntry =
        repository.add(
            CatalogSnapshot(
                MangaDetails(
                    Manga(SourceReference("source", mangaId, """{"id":"$mangaId"}"""), title, status = status),
                    chapters,
                    "fixture-a",
                ),
                10,
            ),
        )

    /** A completed download of [chapter] processed the way the queue processes one; returns its job. */
    fun download(
        manga: LibraryEntry,
        chapter: Chapter,
    ): DownloadJob {
        val job =
            DownloadService(repository, repository, repository)
                .submit(manga.snapshot.details.manga, listOf(chapter), sourceRevision = "fixture-a")
                .single()
        repository.replacePages(
            job.id,
            (0..1).map { index ->
                val page =
                    DownloadPage(
                        job.id,
                        "${chapter.reference.id}:$index",
                        index,
                        SourceReference("source", "${chapter.reference.id}:$index", "{}"),
                        operationId = "op-${job.id}-$index",
                    )
                val bytes = png(20, 20 + index, seed = 7)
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
        val output = processor.process(job, repository.pages(job.id)) { false }
        check(repository.updateJob(job.copy(status = JobStatus.PROCESSING)))
        val processing = checkNotNull(repository.job(job.id))
        check(
            repository.complete(
                processing.copy(status = JobStatus.COMPLETED, sourcePageCount = 2, outputFileCount = output.outputFileCount),
                output,
            ),
        )
        return checkNotNull(repository.job(job.id))
    }

    /** A CBZ exactly as another installation of the platform writes one, with the chapter identity in its manifest. */
    fun platformCbz(
        sourceId: String,
        mangaId: String,
        chapterId: String,
        number: String,
        images: List<ByteArray> = listOf(png(20, 30, 1), png(20, 40, 2)),
        tamper: Boolean = false,
        key: String? = null,
    ): ByteArray {
        val names = images.indices.map { "%06d__000001.png".format(it + 1) }
        val chapter =
            linkedMapOf<String, Any>("sourceId" to sourceId, "mangaId" to mangaId, "chapterId" to chapterId, "number" to number)
                .apply { key?.let { put("key", it) } }
        val manifest =
            JsonValues
                .encode(
                    mapOf(
                        "version" to 1,
                        "downloadId" to "job-of-another-installation",
                        "chapter" to chapter,
                        "sourcePageCount" to images.size,
                        "outputFileCount" to images.size,
                        "options" to mapOf("saveAsCbz" to true, "splitTallImages" to false, "splitTargetHeightPx" to 4096),
                        "sourceChecksums" to images.map(::sha256),
                        "files" to
                            images.mapIndexed { index, bytes ->
                                mapOf(
                                    "page" to index,
                                    "part" to 0,
                                    "name" to names[index],
                                    "bytes" to bytes.size,
                                    "checksum" to if (tamper) "0".repeat(64) else sha256(bytes),
                                )
                            },
                        "warnings" to emptyList<String>(),
                    ),
                ).toByteArray()
        return zip(names.zip(images) + ("manifest.json" to manifest))
    }

    companion object {
        fun png(
            width: Int,
            height: Int,
            seed: Int = 0,
        ): ByteArray = TestImages.png(width, height, seed)

        fun zip(
            entries: List<Pair<String, ByteArray>>,
            level: Int = 0,
        ): ByteArray =
            ByteArrayOutputStream().use { bytes ->
                ZipOutputStream(bytes).use { zip ->
                    zip.setLevel(level)
                    for ((name, content) in entries) {
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(content)
                        zip.closeEntry()
                    }
                }
                bytes.toByteArray()
            }

        fun sha256(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        fun Path.tree(): List<String> =
            if (!Files.exists(this)) {
                emptyList()
            } else {
                Files.walk(this).use { paths ->
                    paths.filter(Files::isRegularFile).map { relativize(it).toString().replace('\\', '/') }.toList()
                }
            }
    }
}
