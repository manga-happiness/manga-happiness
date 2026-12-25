package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.application.repositories.CatalogRepository
import app.mangahappiness.application.services.AutomaticRemovalService
import app.mangahappiness.application.services.ImageEncodingWriter
import app.mangahappiness.application.services.ReadaheadService
import app.mangahappiness.application.services.ReaderPreferenceService
import app.mangahappiness.application.services.ReaderService
import app.mangahappiness.application.services.ReadingApiService
import app.mangahappiness.application.services.ReadingHistoryService
import app.mangahappiness.application.services.ReadingProgressService
import app.mangahappiness.application.services.RealTimeConversionAdministration
import app.mangahappiness.application.services.RealTimeImageConversion
import app.mangahappiness.application.services.TrackerSyncService
import app.mangahappiness.application.stores.ReaderPreferenceStore
import app.mangahappiness.application.stores.RealTimeConversionStore
import app.mangahappiness.application.stores.RunnerSettingsStore
import app.mangahappiness.infrastructure.logging.MdcWorkLog
import app.mangahappiness.infrastructure.storage.HeaderImageInspector
import app.mangahappiness.infrastructure.storage.LocalRealTimeConversionFiles
import app.mangahappiness.infrastructure.storage.MemoryReadaheadWatchStore
import app.mangahappiness.infrastructure.storage.MemoryReadingStore
import app.mangahappiness.server.events.ReadingHistoryEvents
import app.mangahappiness.server.events.ReadingStatusEvents
import org.slf4j.LoggerFactory
import java.nio.file.Path

/**
 * The web reader, the reading API, reader preferences and reading progress. Progress reaches
 * automatic removal and tracker sync, built later, through [automaticRemoval] and [trackerSync],
 * which are read only when a chapter is completed or marked.
 */
class ReadingModule(
    registry: ComponentRegistry,
    stores: PersistenceModule,
    sources: SourceModule,
    downloads: DownloadModule,
    /** libvips, which converts images in real time for the web reader and the reading API. */
    images: ImageEngine,
    /** The folder of real-time conversion files, cleared here before any request. */
    conversionsDirectory: Path,
    automaticRemoval: () -> AutomaticRemovalService,
    trackerSync: () -> TrackerSyncService,
) {
    /**
     * Converts the images the web reader and the reading API serve, by the saved real-time rules; the
     * leftovers of a previous process in its folder are deleted now.
     */
    val conversion =
        registry.add(
            RealTimeImageConversion(
                stores.stored<RealTimeConversionStore>(),
                ImageEncodingWriter(images, HeaderImageInspector()),
                HeaderImageInspector(),
                LocalRealTimeConversionFiles(conversionsDirectory).also { it.prepare() },
                MdcWorkLog(LoggerFactory.getLogger(RealTimeImageConversion::class.java)),
            ),
        )

    /** The administration of the real-time conversion rules and limit; a save drops [conversion]'s snapshot. */
    val conversionSettings = registry.add(RealTimeConversionAdministration(stores.stored(), conversion))

    private val readaheadWatches = MemoryReadaheadWatchStore()
    private val readaheadLogger = LoggerFactory.getLogger(ReadaheadService::class.java)
    val readahead =
        registry.add(
            ReadaheadService(
                readaheadWatches,
                stores.automation,
                stores.stored(),
                sources.service,
                stores.progress,
                stores.downloaded,
                downloads.service,
                later = { work ->
                    Thread.ofVirtual().name("manga-readahead").start {
                        runCatching(work).onFailure { readaheadLogger.warn("Could not admit reading readahead downloads") }
                    }
                },
            ),
        )

    val reader =
        registry.add(
            ReaderService(
                stores.queue,
                stores.downloaded,
                downloads.outputReader,
                MemoryReadingStore(),
                sources.service,
                sources.runtime,
                stores.library,
                stores.cacheSettings,
                stores.stored<CatalogRepository>(),
                leases = sources.supervisor,
                runnerSettings = stores.stored<RunnerSettingsStore>(),
                opened = readahead::recordOpening,
                conversion = conversion,
            ),
        )

    /**
     * The reading API reads only local data: library metadata, stored covers and verified outputs,
     * whose pages it serves through the real-time conversion.
     */
    val readingApi =
        registry.add(
            ReadingApiService(
                stores.library,
                stores.covers,
                stores.downloaded,
                downloads.outputReader,
                stores.personalLibrary,
                conversion,
            ),
        )
    val readerPreferences = registry.add(ReaderPreferenceService(stores.stored<ReaderPreferenceStore>(), stores.library))

    /** A completed chapter queues tracker sends; the provider is never called inside the reader request. */
    val statusChanges = ReadingStatusEvents()
    val historyChanges = ReadingHistoryEvents()
    val readingProgress =
        registry.add(
            ReadingProgressService(
                stores.progress,
                stores.library,
                sources.service,
                stores.downloaded,
                completed = { user, chapter ->
                    runCatching { automaticRemoval().completed(user, chapter) }
                    trackerSync().chapterCompleted(user, chapter)
                },
                marked = { user, chapter, read -> trackerSync().chapterMarked(user, chapter, read) },
                markedRead = { user, chapters -> automaticRemoval().markedRead(user, chapters) },
                statusChanged = statusChanges::changed,
                historyChanged = historyChanges::changed,
                completedFromOpds = { user, chapter, completion ->
                    if (completion.removal) runCatching { automaticRemoval().completed(user, chapter) }
                    if (completion.trackerConnections.isNotEmpty()) {
                        trackerSync().chapterCompleted(user, chapter, completion.trackerConnections)
                    }
                },
            ),
        )

    val history =
        registry.add(
            ReadingHistoryService(
                stores.stored(),
                stores.library,
                stores.covers,
                stores.progress,
                readingProgress,
                historyChanges::changed,
            ),
        )
}
