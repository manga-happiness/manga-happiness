package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.ports.ChapterArchives
import app.mangahappiness.application.ports.DownloadedChapterGuard
import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.application.services.AutomaticSourceUpdateService
import app.mangahappiness.application.services.ChapterVerificationService
import app.mangahappiness.application.services.DownloadCandidateReconciliationService
import app.mangahappiness.application.services.DownloadCoordinator
import app.mangahappiness.application.services.DownloadService
import app.mangahappiness.application.services.ImageEncodingWriter
import app.mangahappiness.application.services.OutputRemovalService
import app.mangahappiness.application.services.ProcessingCoordinator
import app.mangahappiness.application.services.SourceLifecycleService
import app.mangahappiness.application.services.StorageService
import app.mangahappiness.application.services.WorkFolderService
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.application.stores.DownloadCandidateStore
import app.mangahappiness.application.stores.OutputRemovalStore
import app.mangahappiness.application.stores.WorkFolderStore
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.infrastructure.logging.MdcWorkLog
import app.mangahappiness.infrastructure.storage.ChapterOutputRewriter
import app.mangahappiness.infrastructure.storage.CurrentChapterOutputReader
import app.mangahappiness.infrastructure.storage.HeaderImageInspector
import app.mangahappiness.infrastructure.storage.ImageTransformer
import app.mangahappiness.infrastructure.storage.LocalChapterOutputReader
import app.mangahappiness.infrastructure.storage.LocalChapterOutputStore
import app.mangahappiness.infrastructure.storage.LocalChapterProcessor
import app.mangahappiness.infrastructure.storage.LocalDownloadFiles
import app.mangahappiness.infrastructure.storage.LocalWorkFolderFiles
import app.mangahappiness.infrastructure.storage.MemoryDownloadedChapterGuard
import java.nio.file.Path

/**
 * The durable download queue: admission, the download coordinator, the separate processing worker,
 * final outputs and storage, and the source lifecycle that waits for their writers.
 */
class DownloadModule(
    registry: ComponentRegistry,
    stores: PersistenceModule,
    sources: SourceModule,
    downloadDirectory: Path,
    /** libvips: crops the parts of tall images and converts the images of saved chapters. */
    images: ImageEngine,
) {
    val service =
        registry.add(
            DownloadService(stores.queue, stores.settingsStore, sources.service, retrySource = sources.service::retrySource),
        )
    val stagingFiles = registry.add(LocalDownloadFiles(downloadDirectory.resolve("staging")))

    init {
        // Download chunks go straight into the job staging file.
        sources.downloadTargets = stagingFiles
    }

    val coordinator =
        registry.add(
            DownloadCoordinator(
                stores.queue,
                stores.settingsStore,
                sources.runtime,
                sources.service,
                stagingFiles,
                leases = sources.supervisor,
                log = MdcWorkLog(),
            ),
        )

    /**
     * Serializes, per downloaded chapter, output rewrites with every path that deletes or replaces
     * outputs; the one instance of the process (the application is single-instance).
     */
    val chapterGuard: DownloadedChapterGuard = registry.add(MemoryDownloadedChapterGuard())

    val chapterProcessor =
        registry.add(
            LocalChapterProcessor(
                downloadDirectory,
                stagingFiles,
                transformer = ImageTransformer(images),
                writer = ImageEncodingWriter(images, HeaderImageInspector()),
                log = MdcWorkLog(),
                folders = { job -> folders.recorded(job.libraryId, MangaIdentity(job.sourceId, job.mangaId)) },
            ),
        )

    /**
     * Rewrites existing outputs (the image and container conversions, and the work name in their
     * metadata); its startup recovery runs before the reconciliation and before requests are served.
     */
    val outputRewriter = registry.add(ChapterOutputRewriter(downloadDirectory, chapterGuard, stores.downloaded::downloaded))

    /** The one folder of each work: where every output is saved, and the single trip of the chapters outside it. */
    val folders: WorkFolderService =
        registry.add(
            WorkFolderService(
                stores.stored<WorkFolderStore>(),
                stores.downloaded,
                LocalWorkFolderFiles(downloadDirectory),
                chapterGuard,
                outputRewriter,
                log = MdcWorkLog(),
            ),
        )
    val processing: ProcessingCoordinator =
        registry.add(
            ProcessingCoordinator(
                stores.queue,
                chapterProcessor,
                log = MdcWorkLog(),
                sourceLanguage = sources.service::language,
                folders = folders,
            ),
        )

    /** The verified final outputs, shared by the web reader and the reading API (one validation cache). */
    private val localOutputs =
        registry.add(CurrentChapterOutputReader(LocalChapterOutputReader(downloadDirectory), folders::settle))
    val outputReader: ChapterOutputReader = localOutputs

    /** Whole downloaded chapters as CBZ files for delivery, read from the same verified outputs. */
    val archives: ChapterArchives = localOutputs

    /** The explicit SHA-256 check of a downloaded chapter, the only one after its promotion. */
    val chapterVerification = ChapterVerificationService(stores.downloaded, outputReader)
    val chapterOutputs = registry.add(LocalChapterOutputStore(downloadDirectory))
    val storage = registry.add(StorageService(stores.covers, chapterOutputs, stores.downloaded, chapterGuard, stores.thumbnails))

    /** Chooses the downloaded chapter of chapters with more than one copy (migration and key conflicts). */
    val reconciliation =
        registry.add(DownloadCandidateReconciliationService(stores.stored<DownloadCandidateStore>(), outputReader, MdcWorkLog()))

    /** Deletes the outputs recorded for removal, outside any transaction. */
    val outputRemovals =
        registry.add(
            OutputRemovalService(stores.stored<OutputRemovalStore>(), stores.downloaded, chapterOutputs, chapterGuard, MdcWorkLog()),
        )

    /** Installs, updates and removes sources once no download or processing writer still uses them. */
    val sourceLifecycle =
        registry.add(
            SourceLifecycleService(
                stores.catalog,
                stores.installations,
                sources.packageRuntime,
                stores.queue,
                sources.packages,
                sources.service::invalidateSource,
                writers = { sourceId -> coordinator.writers(sourceId) + processing.writers(sourceId) },
                changes = sources.changes,
                activeSdk = sources.supervisor::sdkVersion,
                cleanup = chapterProcessor,
                cancelWork = { job ->
                    val operations = listOfNotNull(job.operationId) + stores.queue.pages(job.id).mapNotNull { it.operationId }
                    operations.distinct().forEach { operation ->
                        try {
                            sources.runtime.cancel(operation)
                        } catch (failure: SourceFailure) {
                            if (failure.code != "OPERATION_NOT_FOUND") throw failure
                        }
                    }
                },
            ),
        )

    /** The updates a scheduled run starts by itself, once no download of the source is unfinished. */
    val sourceUpdates =
        registry.add(
            AutomaticSourceUpdateService(sources.repositories, stores.installations, stores.queue, sourceLifecycle, MdcWorkLog()),
        )
}
