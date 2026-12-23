package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.services.AutomaticDownloadService
import app.mangahappiness.application.services.AutomaticRemovalService
import app.mangahappiness.application.services.CategoryService
import app.mangahappiness.application.services.ChapterCheckCoordinator
import app.mangahappiness.application.services.ChapterUpdateService
import app.mangahappiness.application.services.LibraryMigrationService
import app.mangahappiness.application.services.LibraryUpdateErrorService
import app.mangahappiness.application.services.ManagementService
import app.mangahappiness.application.services.PersonalLibraryService
import app.mangahappiness.application.services.ServerWorkRemovalService
import app.mangahappiness.application.services.WorkClassificationService
import app.mangahappiness.application.services.WorkMetadataService
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.application.stores.ChapterUpdateStore
import app.mangahappiness.application.stores.LibraryUpdateErrorStore
import app.mangahappiness.application.stores.ServerWorkRemovalStore
import app.mangahappiness.application.stores.WorkClassificationStore
import app.mangahappiness.infrastructure.logging.MdcWorkLog
import app.mangahappiness.infrastructure.storage.HeaderImageInspector
import app.mangahappiness.infrastructure.storage.exposed.adapters.ChapterUpdateEvents
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryUpdateErrorEvents
import app.mangahappiness.server.events.LibraryEvents
import java.time.Clock

/**
 * The server and personal libraries: management, categories, migration and removal of works, and
 * library automation (scheduled chapter checks, automatic downloads and automatic removal).
 */
class LibraryModule(
    registry: ComponentRegistry,
    stores: PersistenceModule,
    sources: SourceModule,
    downloads: DownloadModule,
    reading: ReadingModule,
    clock: Clock,
) {
    /** Revisions of library writes, observed by the event stream. */
    val changes = registry.add(LibraryEvents())
    val updateChanges = stores.stored<ChapterUpdateEvents>()

    val management =
        registry.add(
            ManagementService(
                stores.settingsStore,
                stores.queue,
                sources.service,
                downloads.service,
                stores.downloaded,
                sources.libraryCovers,
                stores.categories,
                reading.readingProgress,
                downloads.coordinator::presentationOrder,
                { action -> downloads.coordinator.bulkAction(downloads.service, action) },
                thumbnails = sources.chapterThumbnails,
            ),
        )
    val categories = registry.add(CategoryService(stores.categories, stores.library))

    /** The NSFW classification of works and whether admissions copy it from the source. */
    val classification = registry.add(WorkClassificationService(stores.stored<WorkClassificationStore>(), stores.library))

    /** The name, description, alternative names and cover people choose for a work. */
    val metadata = registry.add(WorkMetadataService(stores.library, sources.libraryCovers, HeaderImageInspector()))
    val personalLibrary = registry.add(PersonalLibraryService(stores.personalLibrary, stores.categories, sources.libraryCovers, management))
    val chapterUpdates = registry.add(ChapterUpdateService(stores.stored<ChapterUpdateStore>(), sources.libraryCovers, management))
    val migration =
        registry.add(
            LibraryMigrationService(
                stores.library,
                stores.installations,
                sources.service,
                covers = sources.libraryCovers,
                migrated = {
                    // The baseline took the thumbnail rows of chapters that left the list; their files go now.
                    runCatching { stores.thumbnails.sweep() }
                },
                downloads = stores.downloaded,
                deleteDownloaded = { downloads.storage.deleteDownloaded(it) },
                log = MdcWorkLog(),
            ),
        )
    val serverWorkRemoval =
        registry.add(
            ServerWorkRemovalService(
                stores.library,
                stores.stored<ServerWorkRemovalStore>(),
                downloads.coordinator,
                downloads.processing,
                stores.covers,
                downloads.chapterProcessor::cleanForLibraryRemoval,
                downloads.chapterGuard,
                stores.thumbnails,
            ),
        )

    // Library automation.
    val automaticRemoval: AutomaticRemovalService =
        registry.add(
            AutomaticRemovalService(
                stores.automation,
                stores.library,
                stores.progress,
                stores.queue,
                stores.downloaded,
                stores.categories,
                { downloads.storage.deleteDownloaded(it) },
            ),
        )
    val automaticDownloads =
        registry.add(
            AutomaticDownloadService(
                stores.automation,
                sources.service,
                downloads.service,
                stores.queue,
                stores.downloaded,
                stores.categories,
            ),
        )

    /**
     * Scheduled and manual chapter checks; automatic downloads receive what each source discovered.
     * Runs and the next check of each work are planned on [clock], as admissions are.
     */
    val chapterChecks =
        registry.add(
            ChapterCheckCoordinator(
                stores.stored<ChapterCheckStore>(),
                sources.service,
                stores.categories,
                now = clock::millis,
                zone = clock.zone,
                sourceFinished = automaticDownloads::admit,
                leases = sources.supervisor,
                log = MdcWorkLog(),
            ),
        )

    /** Revisions of the works with a failed chapter check, and of the runs that change them. */
    val updateErrorChanges = stores.stored<LibraryUpdateErrorEvents>()
    val updateErrors =
        registry.add(
            LibraryUpdateErrorService(
                stores.stored<LibraryUpdateErrorStore>(),
                chapterChecks,
                sources.service,
                stores.queue,
                stores.installations,
                management,
                sources.libraryCovers,
                now = clock::millis,
                log = MdcWorkLog(),
            ),
        )
}
