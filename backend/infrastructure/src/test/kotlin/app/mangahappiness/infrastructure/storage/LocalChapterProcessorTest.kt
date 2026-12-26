package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.SourceDownloadCleanup
import app.mangahappiness.application.models.ChapterMetadata
import app.mangahappiness.application.models.LogFilter
import app.mangahappiness.application.models.LogLevel
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.services.DownloadService
import app.mangahappiness.application.services.ManagementService
import app.mangahappiness.application.services.ProcessingCoordinator
import app.mangahappiness.application.services.SourceLifecycleService
import app.mangahappiness.application.stores.ChapterMaintenanceStore
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationPhase
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.logging.LogBuffer
import app.mangahappiness.infrastructure.logging.LogBufferAppender
import app.mangahappiness.infrastructure.logging.MdcWorkLog
import app.mangahappiness.infrastructure.storage.exposed.tables.JobsTable
import kotlinx.serialization.json.JsonObject
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.ZipFile

@WithPersistence
class LocalChapterProcessorTest {
    @TempDir lateinit var directory: Path
    private val repository by lazy {
        BusinessRepositories(
            PersistenceFixture(directory.resolve("business.sqlite")).also { db ->
                listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
            },
        )
    }
    private val files by lazy { LocalDownloadFiles(directory.resolve("downloads/staging")) }

    private fun parseManifest(bytes: ByteArray) = JsonValues.parse(bytes.toString(Charsets.UTF_8))

    /** A job of the current settings whose received pages are [images] (content type and bytes): a tall PNG and a short one by default. */
    private fun prepare(
        chapterId: String = "chapter",
        chapterName: String = "Chapter",
        images: List<Pair<String, ByteArray>> = listOf("image/png" to TestImages.png(20, 120), "image/png" to TestImages.png(20, 20)),
    ): DownloadJob {
        fun reference(id: String) = SourceReference("source", id, """{"id":"$id"}""")
        val job =
            DownloadService(repository, repository, repository)
                .submit(
                    Manga(reference("manga"), "Title"),
                    listOf(Chapter(reference(chapterId), "manga", chapterName)),
                    sourceRevision = "fixture-a",
                ).single()
        repository.replacePages(
            job.id,
            images.mapIndexed { index, (type, bytes) ->
                val page = DownloadPage(job.id, "$chapterId:$index", index, reference("$chapterId:$index"), operationId = "image-$index")
                val stored = files.receive(page, SourceImage(type, bytes.size.toLong(), ByteArrayInputStream(bytes))) { false }
                page.copy(
                    status = PageStatus.COMPLETE,
                    fileName = stored.fileName,
                    bytes = stored.bytes,
                    contentType = stored.contentType,
                    checksum = stored.checksum,
                )
            },
        )
        return job
    }

    @Test
    fun `an output is built without writing in the downloads folder itself, which may not be the server's`() {
        val root = directory.resolve("downloads")
        val seen = mutableSetOf<String>()
        val processor =
            LocalChapterProcessor(root, files, testTransformer(), testWriter(), archiveEntry = {
                Files.list(root).use { list -> list.forEach { seen += it.fileName.toString() } }
            })
        val jobs =
            listOf(true, false).map { cbz ->
                repository.saveSettings(DownloadSettings(saveAsCbz = cbz, splitTallImages = false))
                prepare("mounted-$cbz")
            }
        // The image prepares these two folders for the server and leaves the mounted one as it is.
        Files.createDirectories(root.resolve("library"))
        val posix = "posix" in root.fileSystem.supportedFileAttributeViews()
        if (posix) Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("r-xr-xr-x"))
        try {
            for (job in jobs) {
                val output = processor.process(job, repository.pages(job.id)) { false }
                assertTrue(Files.exists(root.resolve(output.path)))
            }
        } finally {
            if (posix) Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwxr-xr-x"))
        }
        assertEquals(setOf("library", "staging"), seen)
        assertEquals(emptyList<Path>(), Files.list(root.resolve("staging/.processing")).use { it.toList() })
    }

    @Test
    fun `an unexpected failure is logged by its name, without the path in its message`() {
        val job = prepare("denied")
        assertTrue(repository.updateJob(job.copy(status = JobStatus.PROCESSING)))
        val denied =
            object : app.mangahappiness.application.ChapterProcessor {
                override fun process(
                    job: DownloadJob,
                    pages: List<DownloadPage>,
                    metadata: ChapterMetadata,
                    folder: String,
                    cancelled: () -> Boolean,
                ) = throw java.nio.file.AccessDeniedException("/downloads/private")
            }
        val buffer = LogBuffer(4L * 1024 * 1024)
        LogBufferAppender.attach(buffer).use {
            ProcessingCoordinator(repository, denied, log = MdcWorkLog()).use { coordinator ->
                val deadline = System.nanoTime() + 10_000_000_000
                while (!repository.job(job.id)!!.status.terminal && System.nanoTime() < deadline) {
                    coordinator.tick()
                    Thread.sleep(10)
                }
            }
        }
        assertEquals("OUTPUT_FAILED", repository.job(job.id)!!.errorCode)
        val lines = buffer.page(LogFilter(text = "Processing failed"), null, null, 10).records.map { it.message }
        assertEquals(listOf("Processing failed code=OUTPUT_FAILED error=AccessDeniedException"), lines)
    }

    @Test
    fun `uninstall waits for an interrupted processor to actually stop before deleting its owned files`() {
        val job = prepare("stubborn-writer")
        assertTrue(repository.updateJob(job.copy(status = JobStatus.PROCESSING)))
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val late = directory.resolve("downloads/staging/.processing/${job.id}/late.txt")
        val stubborn =
            object : app.mangahappiness.application.ChapterProcessor {
                override fun process(
                    job: DownloadJob,
                    pages: List<DownloadPage>,
                    metadata: app.mangahappiness.application.models.ChapterMetadata,
                    folder: String,
                    cancelled: () -> Boolean,
                ): app.mangahappiness.application.models.ChapterOutput {
                    check(
                        org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
                            .currentOrNull() == null,
                    )
                    entered.countDown()
                    while (release.count > 0) {
                        try {
                            release.await()
                        } catch (_: InterruptedException) {
                            // Controlled delayed native writer.
                        }
                    }
                    Files.createDirectories(late.parent)
                    Files.writeString(late, "last write before actual settlement")
                    throw FileFailure("CANCELLED")
                }
            }
        ProcessingCoordinator(repository, stubborn).use { processing ->
            processing.tick()
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val storage = SourceRepositories(PersistenceFixture(directory.resolve("business.sqlite")))
            val runtime = SourceLifecycleRecoveryTest.ControlledPackages(storage.installation("source")!!.source)
            val cleanup = LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(), testWriter())
            val lifecycle =
                SourceLifecycleService(
                    storage,
                    storage,
                    runtime,
                    repository,
                    ControlledPackageStore,
                    writers = processing::writers,
                    cleanup = cleanup,
                )
            lifecycle.uninstall("source", "fixture-a", "stubborn-removal")
            try {
                processing.tick()
                lifecycle.reconcile()
                assertEquals(listOf(job.id), processing.writers("source"))
                assertEquals(SourceOperationPhase.REMOVING, lifecycle.operation("stubborn-removal").phase)
                assertTrue(repository.pages(job.id).all(files::verify))
            } finally {
                release.countDown()
            }
            repeat(100) {
                processing.tick()
                lifecycle.reconcile()
                if (!lifecycle.operation("stubborn-removal").phase.terminal) Thread.sleep(10)
            }
            assertEquals(SourceOperationPhase.SUCCEEDED, lifecycle.operation("stubborn-removal").phase)
            assertFalse(Files.exists(late))
        }
    }

    @Test
    fun `the output goes to the folder it is given, taking one an earlier version left unrecorded`() {
        val root = directory.resolve("downloads")
        val processor = LocalChapterProcessor(root, files, testTransformer(), testWriter())
        for (cbz in listOf(false, true)) {
            repository.saveSettings(DownloadSettings(saveAsCbz = cbz, splitTallImages = false))
            val job = prepare("placed-$cbz")
            val pages = repository.pages(job.id)
            val metadata = ChapterMetadata.fromJob(job).copy(series = "Folder name")
            val legacy = "manga-Title-" + DownloadedOutputs.sha256("source".toByteArray()).take(8)
            val before = processor.process(job, pages, folder = legacy) { false }
            assertEquals("library/$legacy", before.path.substringBeforeLast('/'))

            val output = processor.process(job, pages, metadata, "Title [work]") { false }
            assertEquals("library/Title [work]/${before.path.substringAfterLast('/')}", output.path)
            assertEquals("Folder name", output.series)
            assertFalse(Files.exists(root.resolve(before.path)))
            assertTrue(Files.exists(root.resolve(output.path)))
        }
        val job = prepare("refused")
        for (folder in listOf("..", "Title", "a/b [work]")) {
            val failure =
                assertThrows(FileFailure::class.java) { processor.process(job, repository.pages(job.id), folder = folder) { false } }
            assertEquals("INVALID_OUTPUT_PATH", failure.code, folder)
        }
    }

    @Test
    fun `removing a work deletes what its jobs promoted without a record, in the folder of the work or in an earlier one`() {
        val root = directory.resolve("downloads")
        val folder = "Renamed [work]"
        val processor = LocalChapterProcessor(root, files, testTransformer(), testWriter(), folders = { folder })
        val legacy = "manga-Title-" + DownloadedOutputs.sha256("source".toByteArray()).take(8)
        val outputs =
            listOf(folder, legacy).map { place ->
                val job = prepare("orphan-$place")
                val output = processor.process(job, repository.pages(job.id), folder = place) { false }
                assertTrue(repository.updateJob(job.copy(status = JobStatus.CANCELLED)))
                processor.cleanForLibraryRemoval(checkNotNull(repository.job(job.id)))
                root.resolve(output.path)
            }
        assertTrue(outputs.none(Files::exists))
    }

    @Test
    fun `uninstall cancels all unfinished states then reconciles owned files after writer settlement and disk failure`() {
        val processor = LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(), testWriter())
        val completedJob = prepare("completed")
        val completedOutput = processor.process(completedJob, repository.pages(completedJob.id)) { false }
        assertTrue(repository.updateJob(completedJob.copy(status = JobStatus.PROCESSING)))
        assertTrue(repository.complete(repository.job(completedJob.id)!!.copy(status = JobStatus.COMPLETED), completedOutput))
        val statuses = listOf(JobStatus.QUEUED, JobStatus.PAUSED, JobStatus.WAITING_FOR_HUMAN, JobStatus.DOWNLOADING, JobStatus.PROCESSING)
        val selected =
            statuses.map { status ->
                val job = prepare(status.name)
                assertTrue(repository.updateJob(job.copy(status = status)))
                repository.job(job.id)!!
            }
        // Physical promotion occurred, but the completion commit was lost.
        val promoted = selected.last()
        val promotedOutput = processor.process(promoted, repository.pages(promoted.id)) { false }
        val partial = directory.resolve("downloads/staging/${selected.first().id}/orphan.part")
        Files.writeString(partial, "partial")
        val work = directory.resolve("downloads/staging/.processing/${selected.first().id}/images")
        Files.createDirectories(work)
        Files.writeString(work.resolve("cut.png"), "unfinished transform")
        val other = directory.resolve("downloads/staging/other-job/protected.png")
        Files.createDirectories(other.parent)
        Files.writeString(other, "other source")
        val database = PersistenceFixture(directory.resolve("business.sqlite"))
        val storage = SourceRepositories(database)
        val installed = storage.installation("source")!!
        val runtime = SourceLifecycleRecoveryTest.ControlledPackages(installed.source)
        var writing = true
        var diskFailed = false
        val cleanup =
            SourceDownloadCleanup { job ->
                if (!diskFailed && job.id == promoted.id) {
                    diskFailed = true
                    throw FileFailure("CONTROLLED_DISK_FAILURE")
                }
                processor.clean(job)
            }
        var lifecycle =
            SourceLifecycleService(storage, storage, runtime, repository, ControlledPackageStore, writers = {
                if (writing) listOf(promoted.id) else emptyList()
            }, cleanup = cleanup)
        lifecycle.uninstall("source", installed.revision, "uninstall")
        assertTrue(selected.all { repository.job(it.id)!!.status == JobStatus.CANCELLED })
        assertTrue(selected.all { repository.job(it.id)!!.errorCode == "SOURCE_UNINSTALLED" })
        assertEquals(JobStatus.COMPLETED, repository.job(completedJob.id)!!.status)
        assertFalse(repository.updateJob(promoted.copy(status = JobStatus.COMPLETED)))
        lifecycle.reconcile()
        assertTrue(Files.exists(directory.resolve("downloads").resolve(promotedOutput.path)))
        assertTrue(storage.cleanupJobs("uninstall").none { it.complete })
        writing = false
        lifecycle.reconcile()
        assertEquals(SourceOperationPhase.CLEANUP_PENDING, lifecycle.operation("uninstall").phase)
        assertEquals("CONTROLLED_DISK_FAILURE", storage.cleanupJobs("uninstall").single { !it.complete }.errorCode)
        assertTrue(runtime.installedSources().isNotEmpty())
        val reopened = SourceRepositories(PersistenceFixture(directory.resolve("business.sqlite")))
        lifecycle = SourceLifecycleService(reopened, reopened, runtime, repository, ControlledPackageStore, cleanup = processor)
        repeat(3) { lifecycle.reconcile() }
        assertEquals(SourceOperationPhase.SUCCEEDED, lifecycle.operation("uninstall").phase)
        assertTrue(reopened.installation("source") == null)
        assertTrue(reopened.barrier("source") == null)
        assertTrue(reopened.cleanupJobs("uninstall").all { it.complete })
        for (job in selected) {
            assertFalse(Files.exists(directory.resolve("downloads/staging/${job.id}")))
            assertFalse(Files.exists(directory.resolve("downloads/staging/.processing/${job.id}")))
            assertTrue(repository.pages(job.id).all { it.fileName == null && it.bytes == null })
            assertEquals(JobStatus.CANCELLED, repository.job(job.id)!!.status)
        }
        assertFalse(Files.exists(directory.resolve("downloads").resolve(promotedOutput.path)))
        assertTrue(Files.exists(directory.resolve("downloads").resolve(completedOutput.path)))
        assertTrue(repository.pages(completedJob.id).all(files::verify))
        assertEquals("other source", Files.readString(other))
        assertThrows(app.mangahappiness.application.QueueFailure::class.java) {
            DownloadService(repository, repository, repository).retry(selected.first().id)
        }
        assertTrue(reopened.createInstallation(installed.copy(revision = "new-installation")))
        assertTrue(selected.all { repository.job(it.id)!!.status == JobStatus.CANCELLED })
    }

    @Test
    fun `all four persisted preference snapshots produce ordered folder or valid CBZ and remain idempotent after reopen`() {
        for (cbz in listOf(false, true)) {
            for (split in listOf(false, true)) {
                repository.saveSettings(DownloadSettings(saveAsCbz = cbz, splitTallImages = split, splitTargetHeightPx = 50))
                val job = prepare("$cbz-$split")
                repository.saveSettings(DownloadSettings(saveAsCbz = !cbz, splitTallImages = !split))
                val processor = LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(), testWriter())
                val output = processor.process(job, repository.pages(job.id)) { false }
                val path = directory.resolve("downloads").resolve(output.path)
                assertEquals(2, output.sourcePageCount)
                assertEquals(if (split) 4 else 2, output.outputFileCount)
                val manifest =
                    if (cbz) {
                        assertTrue(Files.isRegularFile(path))
                        assertTrue(path.toString().endsWith(".cbz"))
                        ZipFile(path.toFile()).use { zip ->
                            val value = zip.getInputStream(zip.getEntry("manifest.json")).use { parseManifest(it.readAllBytes()) }
                            val names =
                                value
                                    .field("files")
                                    .elements()
                                    .map { scalar(it.field("name")) }
                            assertEquals(
                                names + listOf("ComicInfo.xml", "manifest.json"),
                                zip
                                    .entries()
                                    .asSequence()
                                    .map { it.name }
                                    .toList(),
                            )
                            if (!split) {
                                for ((index, name) in names.withIndex()) {
                                    assertArrayEquals(
                                        Files.readAllBytes(
                                            files.resolve(repository.pages(job.id)[index]),
                                        ),
                                        zip.getInputStream(zip.getEntry(name)).use {
                                            it.readAllBytes()
                                        },
                                    )
                                }
                            }
                            value
                        }
                    } else {
                        assertTrue(Files.isDirectory(path))
                        val value = JsonValues.parse(Files.readString(path.resolve("manifest.json")))
                        if (!split) {
                            for ((index, value) in value
                                .field("files")
                                .elements()
                                .withIndex()) {
                                assertArrayEquals(
                                    Files.readAllBytes(files.resolve(repository.pages(job.id)[index])),
                                    Files.readAllBytes(path.resolve(scalar(value.field("name")))),
                                )
                            }
                        }
                        value
                    }
                val xml =
                    if (cbz) {
                        ZipFile(path.toFile()).use { zip ->
                            zip.getInputStream(zip.getEntry("ComicInfo.xml")).use { it.readAllBytes() }
                        }
                    } else {
                        assertEquals(
                            manifest
                                .field("files")
                                .elements()
                                .map { scalar(it.field("name")) }
                                .toSet() +
                                setOf("ComicInfo.xml", "manifest.json"),
                            Files.list(path).use { it.map { file -> file.fileName.toString() }.toList().toSet() },
                        )
                        Files.readAllBytes(path.resolve("ComicInfo.xml"))
                    }
                val declared = manifest.field("metadata").elements().single()
                assertEquals("ComicInfo.xml", scalar(declared.field("name")))
                assertEquals(xml.size.toLong(), declared.field("bytes").longValue())
                assertEquals(
                    java.util.HexFormat
                        .of()
                        .formatHex(
                            java.security.MessageDigest
                                .getInstance("SHA-256")
                                .digest(xml),
                        ),
                    scalar(declared.field("checksum")),
                )
                assertTrue(xml.decodeToString().contains("<PageCount>${output.outputFileCount}</PageCount>"))
                assertFalse(xml.decodeToString().contains("<LanguageISO>"))
                assertEquals(cbz, manifest.field("options").field("saveAsCbz").flagValue())
                assertEquals(split, manifest.field("options").field("splitTallImages").flagValue())
                assertEquals(2, manifest.field("sourcePageCount").intValue())
                assertEquals(if (split) 4 else 2, manifest.field("outputFileCount").intValue())
                val modified = Files.getLastModifiedTime(path)
                val reopened =
                    BusinessRepositories(
                        PersistenceFixture(directory.resolve("business.sqlite")).also { db ->
                            listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
                        },
                    )
                assertEquals(
                    output,
                    LocalChapterProcessor(
                        directory.resolve("downloads"),
                        files,
                        testTransformer(),
                        testWriter(),
                    ).process(reopened.job(job.id)!!, reopened.pages(job.id)) {
                        false
                    },
                )
                assertEquals(modified, Files.getLastModifiedTime(path))
                assertTrue(repository.pages(job.id).all(files::verify))
            }
        }
    }

    @Test
    fun `new folder and CBZ outputs record the chapter identity and refuse a divergent one as a conflict`() {
        for (cbz in listOf(false, true)) {
            repository.saveSettings(DownloadSettings(saveAsCbz = cbz, splitTallImages = false))
            val job = prepare("identity-$cbz", "Capítulo 12")
            assertEquals("12", job.chapterNumber)
            val output =
                LocalChapterProcessor(
                    directory.resolve("downloads"),
                    files,
                    testTransformer(),
                    testWriter(),
                ).process(job, repository.pages(job.id)) {
                    false
                }
            val path = directory.resolve("downloads").resolve(output.path)
            val manifest =
                if (cbz) {
                    ZipFile(path.toFile()).use { zip ->
                        zip.getInputStream(zip.getEntry("manifest.json")).use { parseManifest(it.readAllBytes()) }
                    }
                } else {
                    JsonValues.parse(Files.readString(path.resolve("manifest.json")))
                }
            assertEquals(1, manifest.field("version").intValue())
            val chapter = manifest.field("chapter")
            assertEquals(
                listOf("source", "manga", "identity-$cbz", "12"),
                listOf("sourceId", "mangaId", "chapterId", "number").map {
                    scalar(chapter.field(it))
                },
            )
            // The same output revalidated for a job naming another chapter is a conflict.
            val conflict =
                assertThrows(FileFailure::class.java) {
                    LocalChapterProcessor(
                        directory.resolve("downloads"),
                        files,
                        testTransformer(),
                        testWriter(),
                    ).process(job.copy(chapterId = "another"), repository.pages(job.id)) { false }
                }
            assertEquals("OUTPUT_CONFLICT", conflict.code)
            assertEquals(
                output,
                LocalChapterProcessor(
                    directory.resolve("downloads"),
                    files,
                    testTransformer(),
                    testWriter(),
                ).process(job, repository.pages(job.id)) { false },
            )
        }
    }

    @Test
    fun `interrupted archive and cut are rebuilt from originals without promoting partial output`() {
        repository.saveSettings(DownloadSettings(splitTargetHeightPx = 50))
        val job = prepare()
        var partial: Path? = null
        val broken =
            LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(), testWriter(), archiveEntry = { name ->
                Files.walk(directory.resolve("downloads/library")).use { paths ->
                    partial = paths.filter { it.toString().endsWith(".cbz.part") }.findFirst().orElseThrow()
                }
                if (name == "ComicInfo.xml") throw IOException("controlled interruption")
            })
        assertThrows(IOException::class.java) { broken.process(job, repository.pages(job.id)) { false } }
        assertNotNull(partial)
        assertFalse(Files.exists(partial!!))
        assertFalse(Files.exists(partial.resolveSibling(partial.fileName.toString().removeSuffix(".part"))))
        assertTrue(repository.pages(job.id).all(files::verify))
        // Recreate only owned crash leftovers, as if a process was killed before finally.
        Files.writeString(partial, "incomplete ZIP")
        val leftover = directory.resolve("downloads/staging/.processing/${job.id}/images")
        Files.createDirectories(leftover)
        Files.writeString(leftover.resolve("incomplete.jpg"), "incomplete JPEG")
        val output =
            LocalChapterProcessor(
                directory.resolve("downloads"),
                files,
                testTransformer(),
                testWriter(),
            ).process(job, repository.pages(job.id)) {
                false
            }
        assertTrue(Files.isRegularFile(directory.resolve("downloads").resolve(output.path)))
        assertFalse(Files.exists(partial))
        assertFalse(Files.exists(leftover))
        val second = prepare("cut")
        // The engine is stopped by a cancellation while it writes the second part.
        val cancelled =
            LocalChapterProcessor(
                directory.resolve("downloads"),
                files,
                testTransformer(
                    FakeImageEngine(beforeRender = { call, _ ->
                        if (call == 2) throw ImageEngineFailure(ImageEngineFailure.CANCELLED)
                    }),
                ),
                testWriter(),
            )
        assertThrows(FileFailure::class.java) { cancelled.process(second, repository.pages(second.id)) { false } }
        assertTrue(repository.pages(second.id).all(files::verify))
        assertEquals(
            4,
            LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(), testWriter())
                .process(second, repository.pages(second.id)) {
                    false
                }.outputFileCount,
        )
    }

    @Test
    fun `processing persists visible fallback warning and can reconcile completed output after lost result`() {
        repository.saveSettings(DownloadSettings(splitTargetHeightPx = 50))
        val job = prepare()
        assertTrue(repository.updateJob(job.copy(status = JobStatus.PROCESSING)))
        // libvips fails on the second part of the tall page: the page stays whole, with a warning.
        val engine =
            FakeImageEngine(beforeRender = { call, _ ->
                if (call == 2) throw ImageEngineFailure(ImageEngineFailure.FAILED)
            })
        val processor = LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(engine), testWriter(engine))
        ProcessingCoordinator(repository, processor).use { coordinator ->
            repeat(150) {
                coordinator.tick()
                if (!repository.job(job.id)!!.status.terminal) Thread.sleep(10)
            }
        }
        val completed = repository.job(job.id)!!
        assertEquals(JobStatus.COMPLETED_WITH_WARNING, completed.status)
        assertTrue(completed.warning!!.contains("page 1: IMAGE_PROCESSING_FALLBACK"))
        assertEquals(2, completed.outputFileCount)
        assertEquals(2, completed.sourcePageCount)
        // A crash after promotion but before committing completion only revalidates the existing output.
        val before = checkNotNull(repository.downloaded(job.id))
        val database = PersistenceFixture(directory.resolve("business.sqlite"))
        database.write {
            val updated =
                JobsTable.update({ JobsTable.externalId eq completed.id }) {
                    it[JobsTable.status] = JobStatus.PROCESSING.name
                    it[JobsTable.revision] = JobsTable.revision + 1L
                }
            check(updated == 1)
        }
        val revalidating = LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(), testWriter())
        ProcessingCoordinator(repository, revalidating).use { coordinator ->
            repeat(100) {
                coordinator.tick()
                if (!repository.job(job.id)!!.status.terminal) Thread.sleep(10)
            }
        }
        assertEquals(JobStatus.COMPLETED_WITH_WARNING, repository.job(job.id)!!.status)
        // The revalidated output is registered again at the same place, under the job's id.
        val after = checkNotNull(repository.downloaded(job.id))
        assertEquals(before.relativePath to before.fileCount, after.relativePath to after.fileCount)
    }

    @Test
    fun `a PNG chapter converted to WebP as a folder and as a CBZ keeps the manifest, ComicInfo and logs one INFO line`() {
        for (cbz in listOf(false, true)) {
            repository.saveSettings(DownloadSettings(saveAsCbz = cbz, splitTallImages = false, imageEncoding = ImageEncoding.Webp(90)))
            val job = prepare("webp-$cbz", images = List(3) { "image/png" to TestImages.png(20, 30 + it, seed = it) })
            assertEquals(ImageEncoding.Webp(90), job.options.imageEncoding)
            val engine = FakeImageEngine()
            val log = RecordingWorkLog()
            val processor = LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(engine), testWriter(engine), log)
            val output = processor.process(job, repository.pages(job.id)) { false }
            assertEquals(null, output.warning)
            assertEquals(3 to 3, output.sourcePageCount to output.outputFileCount)
            val (images, manifest, comicInfo) = read(directory.resolve("downloads").resolve(output.path), cbz)
            assertEquals((1..3).map { "%06d__000001.webp".format(it) }, images.map { it.first })
            images.forEachIndexed { index, (_, bytes) ->
                assertEquals("webp", ImageHeaders.detect(bytes))
                assertEquals(20 to 30 + index, ImageHeaders.dimensions(bytes))
            }
            // The manifest stays version 1 without a field for the encoding.
            assertEquals(1, manifest.field("version").intValue())
            assertEquals(MANIFEST_FIELDS, manifest.keys.toList())
            assertEquals(listOf("saveAsCbz", "splitTallImages", "splitTargetHeightPx"), (manifest["options"] as JsonObject).keys.toList())
            assertTrue(comicInfo.decodeToString().contains("<PageCount>3</PageCount>"))
            val before = repository.pages(job.id).sumOf { it.bytes!! }
            val after = images.sumOf { it.second.size.toLong() }
            assertEquals(
                listOf(
                    "INFO Image conversion (save): download ${job.id} (work \"Title\", chapter \"Chapter\") to WEBP: " +
                        "3 images converted, 0 as JPEG, 0 kept, $before -> $after bytes",
                ),
                log.lines,
            )
            // A resumption finds the promoted output and only validates it: no conversion, no line.
            val renders = engine.renders.size
            assertEquals(output, processor.process(job, repository.pages(job.id)) { false })
            assertEquals(renders, engine.renders.size)
            assertEquals(1, log.lines.size)
            assertFalse(Files.exists(directory.resolve("downloads/staging/.processing/${job.id}")))
        }
    }

    @Test
    fun `pages already in the target keep their bytes, an animated GIF is kept and a chapter without changes writes no line`() {
        repository.saveSettings(DownloadSettings(splitTallImages = false, imageEncoding = ImageEncoding.Jpeg(80)))
        val jpeg = TestImages.jpegHeader(20, 30)
        val gif = javaClass.getResourceAsStream("/images/animated.gif")!!.use { it.readAllBytes() }
        val job = prepare("kept", images = listOf("image/jpeg" to jpeg, "image/gif" to gif, "image/png" to TestImages.png(20, 20)))
        val engine = FakeImageEngine(pages = { if (it.fileName.toString().endsWith(".gif")) 2 else 1 })
        val log = RecordingWorkLog()
        val processor = LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(engine), testWriter(engine), log)
        val output = processor.process(job, repository.pages(job.id)) { false }
        assertEquals(null, output.warning)
        val (images) = read(directory.resolve("downloads").resolve(output.path), true)
        assertEquals(listOf("000001__000001.jpg", "000002__000001.gif", "000003__000001.jpg"), images.map { it.first })
        assertArrayEquals(jpeg, images[0].second)
        assertArrayEquals(gif, images[1].second)
        assertEquals("jpg", ImageHeaders.detect(images[2].second))
        assertEquals(listOf(ImageEncoding.Jpeg(80)), engine.encodings)
        assertEquals(1, log.lines.size)
        assertTrue(
            log.lines.single().endsWith(
                "to JPEG: 1 images converted, 0 as JPEG, 2 kept, ${jpeg.size + gif.size +
                    repository
                        .pages(
                            job.id,
                        )[2]
                        .bytes!!
                } -> ${jpeg.size + gif.size + images[2].second.size} bytes",
            ),
        )

        val same = prepare("same", images = List(2) { "image/jpeg" to TestImages.jpegHeader(20, 30 + it) })
        val quiet = RecordingWorkLog()
        LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(engine), testWriter(engine), quiet)
            .process(same, repository.pages(same.id)) { false }
        assertEquals(emptyList<String>(), quiet.lines)
    }

    @Test
    fun `Format outside the filter - a PNG page keeps the bytes received while a WebP page of the filter is converted`() {
        repository.saveSettings(
            DownloadSettings(
                splitTallImages = false,
                imageEncoding = ImageEncoding.Jpeg(90),
                imageSourceFormats = setOf(ImageFormat.WEBP, ImageFormat.AVIF),
            ),
        )
        val png = TestImages.png(20, 20)
        val job = prepare("filtered", images = listOf("image/png" to png, "image/webp" to TestImages.webpHeader(20, 30)))
        assertEquals(ImageConversionTarget(ImageEncoding.Jpeg(90), setOf(ImageFormat.WEBP, ImageFormat.AVIF)), job.options.imageTarget)
        val engine = FakeImageEngine()
        val log = RecordingWorkLog()
        val output =
            LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(engine), testWriter(engine), log)
                .process(job, repository.pages(job.id)) { false }
        assertEquals(null, output.warning)
        val (images) = read(directory.resolve("downloads").resolve(output.path), true)
        assertEquals(listOf("000001__000001.png", "000002__000001.jpg"), images.map { it.first })
        assertArrayEquals(png, images[0].second)
        assertEquals(20 to 30, ImageHeaders.dimensions(images[1].second))
        assertEquals(listOf(ImageEncoding.Jpeg(90)), engine.encodings)
        assertTrue(log.lines.single().contains("to JPEG: 1 images converted, 0 as JPEG, 1 kept"), log.lines.single())
    }

    @Test
    fun `WebP to PNG - a WebP page with a PNG conversion is saved as a PNG of the same size`() {
        repository.saveSettings(DownloadSettings(splitTallImages = false, imageEncoding = ImageEncoding.Png, imageQuality = 60))
        val job = prepare("png", images = listOf("image/webp" to TestImages.webpHeader(20, 30), "image/png" to TestImages.png(20, 20)))
        assertEquals(ImageEncoding.Png, job.options.imageEncoding)
        val engine = FakeImageEngine()
        val log = RecordingWorkLog()
        val output =
            LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(engine), testWriter(engine), log)
                .process(job, repository.pages(job.id)) { false }
        assertEquals(null, output.warning)
        val (images) = read(directory.resolve("downloads").resolve(output.path), true)
        assertEquals(listOf("000001__000001.png", "000002__000001.png"), images.map { it.first })
        assertEquals("png", ImageHeaders.detect(images[0].second))
        assertEquals(20 to 30, ImageHeaders.dimensions(images[0].second))
        // The PNG page already is in the target format: its bytes are the ones received.
        assertArrayEquals(Files.readAllBytes(files.resolve(repository.pages(job.id)[1])), images[1].second)
        assertEquals(listOf<ImageEncoding>(ImageEncoding.Png), engine.encodings)
        assertTrue(log.lines.single().contains("to PNG: 1 images converted, 0 as JPEG, 1 kept"), log.lines.single())
    }

    @Test
    fun `a page that cannot be converted saves the chapter unconverted with a warning and a single WARN line`() {
        repository.saveSettings(DownloadSettings(splitTargetHeightPx = 50, imageEncoding = ImageEncoding.Webp(90)))
        val job = prepare("unconverted")
        // The tall first page is split into WebP parts; the whole second page fails in the writer.
        val engine =
            FakeImageEngine(beforeRender = { _, destination ->
                if (destination.parent.fileName.toString() == "scratch") throw ImageEngineFailure(ImageEngineFailure.FAILED)
            })
        val log = RecordingWorkLog()
        val processor = LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(engine), testWriter(engine), log)
        val output = processor.process(job, repository.pages(job.id)) { false }
        assertEquals("IMAGE_CONVERSION_FAILED: IMAGE_ENGINE_FAILED", output.warning)
        assertEquals(List(4) { ImageEncoding.Webp(90) } + List(3) { ImageEncoding.Jpeg(100) }, engine.encodings)
        val (images, manifest) = read(directory.resolve("downloads").resolve(output.path), true)
        // Built again as without a conversion: JPEG 100 parts and the page as it was received.
        assertEquals((1..3).map { "000001__%06d.jpg".format(it) } + "000002__000001.png", images.map { it.first })
        assertArrayEquals(Files.readAllBytes(files.resolve(repository.pages(job.id)[1])), images[3].second)
        assertEquals(listOf("IMAGE_CONVERSION_FAILED: IMAGE_ENGINE_FAILED"), manifest.field("warnings").elements().map(::scalar))
        assertEquals(
            listOf(
                "WARN Image conversion (save): download ${job.id} (work \"Title\", chapter \"Chapter\") to WEBP failed and was saved " +
                    "unconverted, code IMAGE_ENGINE_FAILED",
            ),
            log.lines,
        )
        assertFalse(Files.exists(directory.resolve("downloads/staging/.processing/${job.id}")))
        // A resumption accepts the unconverted output with the same warning.
        assertEquals(output, processor.process(job, repository.pages(job.id)) { false })
        assertEquals(1, log.lines.size)
    }

    @Test
    fun `a cancellation while a whole page is converted interrupts the chapter without the unconverted fallback`() {
        repository.saveSettings(DownloadSettings(splitTallImages = false, imageEncoding = ImageEncoding.Webp(90)))
        val job = prepare("cancelled-conversion")
        val engine =
            FakeImageEngine(beforeRender = { call, _ ->
                if (call == 2) throw ImageEngineFailure(ImageEngineFailure.CANCELLED)
            })
        val log = RecordingWorkLog()
        val processor = LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(engine), testWriter(engine), log)
        val failure = assertThrows(FileFailure::class.java) { processor.process(job, repository.pages(job.id)) { false } }
        assertEquals("CANCELLED", failure.code)
        assertEquals(2, engine.renders.size, "no second build after a cancellation")
        assertEquals(emptyList<String>(), log.lines)
        assertFalse(Files.exists(directory.resolve("downloads/staging/.processing/${job.id}")))
        assertTrue(
            Files.notExists(directory.resolve("downloads/library")) ||
                Files.walk(directory.resolve("downloads/library")).use { paths -> paths.noneMatch { job.id in it.toString() } },
        )
        assertTrue(repository.pages(job.id).all(files::verify))
    }

    @Test
    fun `without a conversion the writer is never used and pages are copied as before`() {
        repository.saveSettings(DownloadSettings(splitTargetHeightPx = 50))
        val job = prepare("keep")
        assertEquals(ImageEncoding.Keep, job.options.imageEncoding)
        val engine = FakeImageEngine()
        val log = RecordingWorkLog()
        val output =
            LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(engine), testWriter(engine), log)
                .process(job, repository.pages(job.id)) { false }
        assertEquals(null, output.warning)
        assertEquals(List(3) { ImageEncoding.Jpeg(100) }, engine.encodings)
        assertEquals(1, engine.probes.size, "only the tall page is probed, by the split")
        val (images) = read(directory.resolve("downloads").resolve(output.path), true)
        assertArrayEquals(Files.readAllBytes(files.resolve(repository.pages(job.id)[1])), images[3].second)
        assertEquals(emptyList<String>(), log.lines)
    }

    @Test
    fun `downloads complete converted without a maintenance run, or with a warning when a page fails, logged with the job context`() {
        repository.saveSettings(DownloadSettings(splitTargetHeightPx = 50, imageEncoding = ImageEncoding.Webp(90)))
        val converted = prepare("end-to-end")
        val failing = prepare("end-to-end-failing", images = List(2) { "image/png" to TestImages.png(20, 20 + it) })
        for (job in listOf(converted, failing)) assertTrue(repository.updateJob(job.copy(status = JobStatus.PROCESSING)))
        val engine =
            FakeImageEngine(beforeRender = { _, destination ->
                if (failing.id in destination.toString()) throw ImageEngineFailure(ImageEngineFailure.FAILED)
            })
        val buffer = LogBuffer(4L * 1024 * 1024)
        LogBufferAppender.attach(buffer).use {
            val processor =
                LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(engine), testWriter(engine), MdcWorkLog())
            ProcessingCoordinator(repository, processor, log = MdcWorkLog()).use { coordinator ->
                repeat(300) {
                    coordinator.tick()
                    if (listOf(converted, failing).any { !repository.job(it.id)!!.status.terminal }) Thread.sleep(10)
                }
            }
        }
        val reader = LocalChapterOutputReader(directory.resolve("downloads"))
        val done = repository.job(converted.id)!!
        assertEquals(JobStatus.COMPLETED, done.status)
        assertEquals(null, done.warning)
        assertEquals(List(4) { "image/webp" }, reader.images(checkNotNull(repository.downloaded(converted.id)))!!.map { it.contentType })
        val unconverted = repository.job(failing.id)!!
        assertEquals(JobStatus.COMPLETED_WITH_WARNING, unconverted.status)
        assertEquals("IMAGE_CONVERSION_FAILED: IMAGE_ENGINE_FAILED", unconverted.warning)
        assertEquals(List(2) { "image/png" }, reader.images(checkNotNull(repository.downloaded(failing.id)))!!.map { it.contentType })
        // No maintenance run is created or needed.
        val maintenance = PersistenceFixture(directory.resolve("business.sqlite")).bean<ChapterMaintenanceStore>()
        assertEquals(null, maintenance.active())
        assertEquals(null, maintenance.current(ChapterMaintenanceKind.IMAGE_FORMAT))
        for ((job, level) in listOf(converted to LogLevel.INFO, failing to LogLevel.WARN)) {
            val record =
                buffer
                    .page(LogFilter(text = "Image conversion (save)", context = mapOf("job" to setOf(job.id))), null, null, 10)
                    .records
                    .single()
            assertEquals(level, record.level)
            assertEquals(mapOf("job" to job.id, "source" to "source"), record.context)
        }
    }

    /** The image entries (name and bytes) of the output at [path], in reading order, its manifest and its `ComicInfo.xml`. */
    private fun read(
        path: Path,
        cbz: Boolean,
    ): Triple<List<Pair<String, ByteArray>>, JsonObject, ByteArray> {
        if (cbz) {
            ZipFile(path.toFile()).use { zip ->
                fun entry(name: String) = zip.getInputStream(zip.getEntry(name)).use { it.readAllBytes() }
                val manifest = parseManifest(entry("manifest.json")) as JsonObject
                val names = manifest.field("files").elements().map { scalar(it.field("name")) }
                assertEquals(
                    names + listOf("ComicInfo.xml", "manifest.json"),
                    zip
                        .entries()
                        .asSequence()
                        .map { it.name }
                        .toList(),
                )
                return Triple(names.map { it to entry(it) }, manifest, entry("ComicInfo.xml"))
            }
        }
        val manifest = parseManifest(Files.readAllBytes(path.resolve("manifest.json"))) as JsonObject
        val names = manifest.field("files").elements().map { scalar(it.field("name")) }
        assertEquals(
            names.toSet() + setOf("ComicInfo.xml", "manifest.json"),
            Files.list(path).use { it.map { file -> file.fileName.toString() }.toList().toSet() },
        )
        return Triple(names.map { it to Files.readAllBytes(path.resolve(it)) }, manifest, Files.readAllBytes(path.resolve("ComicInfo.xml")))
    }

    private companion object {
        /** The fields of a version 1 manifest, in order. */
        val MANIFEST_FIELDS =
            listOf(
                "version",
                "downloadId",
                "chapter",
                "sourcePageCount",
                "outputFileCount",
                "options",
                "sourceChecksums",
                "files",
                "metadata",
                "warnings",
            )
    }
}
