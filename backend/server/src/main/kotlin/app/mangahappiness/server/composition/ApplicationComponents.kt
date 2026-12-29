package app.mangahappiness.server.composition

import app.mangahappiness.application.services.OutboundProxyService
import app.mangahappiness.application.stores.OutboundProxyStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.proxies.ProxyCategory
import app.mangahappiness.infrastructure.backup.RestoreSwap
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import app.mangahappiness.server.composition.modules.AccountModule
import app.mangahappiness.server.composition.modules.BackupModule
import app.mangahappiness.server.composition.modules.ChapterImportModule
import app.mangahappiness.server.composition.modules.ChapterMaintenanceModule
import app.mangahappiness.server.composition.modules.ComponentRegistry
import app.mangahappiness.server.composition.modules.DownloadModule
import app.mangahappiness.server.composition.modules.LibraryModule
import app.mangahappiness.server.composition.modules.LogModule
import app.mangahappiness.server.composition.modules.MihonModule
import app.mangahappiness.server.composition.modules.OpdsModule
import app.mangahappiness.server.composition.modules.PersistenceModule
import app.mangahappiness.server.composition.modules.ReadingModule
import app.mangahappiness.server.composition.modules.RestoreModule
import app.mangahappiness.server.composition.modules.SourceModule
import app.mangahappiness.server.composition.modules.TrackerModule
import app.mangahappiness.server.composition.modules.WebhookModule
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.nio.file.Path
import java.time.Clock
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The composition root: one module per area, built by hand in dependency order from [settings].
 * The business database opens first, so a migration or schema failure stops before anything else is
 * built. [close] releases components in reverse order of construction, closing the pool last.
 * Business records and chapter check planning read [clock], the system clock outside tests.
 */
class ApplicationComponents internal constructor(
    val settings: ServerSettings,
    imageEngine: ((downloadDirectory: Path) -> ImageEngineSetup)?,
    clock: Clock = Clock.systemDefaultZone(),
) : AutoCloseable {
    constructor(settings: ServerSettings) : this(settings, null)

    private val registry = ComponentRegistry()

    /**
     * The business volume. `data/` holds what only the application reads (database, backups, covers,
     * restore, staging and conversions); the runner reads `source-packages/` and `runner/` through its
     * group, and may only traverse the root to reach them.
     */
    private val businessDirectory = Path.of(settings.string("manga.data-directory", "data/business"))
    private val dataDirectory = businessDirectory.resolve("data")
    private val downloadDirectory = Path.of(settings.string("manga.download-directory", "downloads"))
    val publicUrl: String = settings.string("manga.public-url", "http://localhost:8080")

    /** The deployment prefix every route is served under; checked against [publicUrl] before anything opens. */
    val basePath: BasePath = BasePath.parse(settings.string("manga.base-path", ""))

    /** The public origin followed by [basePath], the base of the absolute links the server generates. */
    val publicBase: String = basePath.publicBase(publicUrl)

    /** Virtual threads for the synchronous use cases; route handlers never block the CIO threads. */
    private val blockingExecutor: ExecutorService = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("manga-work-", 0).factory())
    val blocking: ExecutorCoroutineDispatcher = blockingExecutor.asCoroutineDispatcher()

    /**
     * A restore applied before the last stop swaps the database files now, before Flyway opens them.
     * Only the database this server derives from its data directory is ever swapped.
     */
    private val restoreSwapped: Boolean =
        settings.string("manga.sqlite.url", "").isBlank() &&
            RestoreSwap.applyPending(
                RestoreModule.restoreDirectory(dataDirectory),
                dataDirectory.resolve("business.sqlite"),
                downloadDirectory.resolve("library"),
            )

    /** Logs reach the buffer from here on, also while the database opens. */
    private val logBuffer = LogModule.attach(registry)

    private val stores = PersistenceModule(settings, dataDirectory, clock)
    val persistence: BusinessPersistence get() = stores.persistence

    val proxies =
        OutboundProxyService(
            stores.stored<OutboundProxyStore>(),
            stores.stored<SourceInstallationStore>(),
        ) { diff ->
            if (diff.sources.isNotEmpty()) sources.supervisor.networkChanged()
            if (ProxyCategory.REPOSITORIES in diff.categories) sources.distribution.refreshNetwork()
            if (ProxyCategory.RUNNER_RELEASES in diff.categories) sources.releaseHttp.refreshNetwork()
            if (ProxyCategory.TRACKERS in diff.categories) trackers.http.refresh()
            if (ProxyCategory.WEBHOOKS in diff.categories) webhooks.sender.refreshNetwork()
        }

    val sources: SourceModule =
        SourceModule(
            registry,
            settings,
            stores,
            dataDirectory,
            businessDirectory,
            proxies,
            automaticUpdates = { downloads.sourceUpdates.start() },
        ) { library.chapterChecks.nextScheduledAt() }

    /** libvips, the only image transformer; [MangaServer.start] checks it before serving requests. */
    internal val images: ImageEngineSetup = imageEngine?.invoke(downloadDirectory) ?: ImageEngineSetup.vips(downloadDirectory)
    val downloads = DownloadModule(registry, stores, sources, downloadDirectory, images.engine)

    /** The bulk maintenance of downloaded chapters (image format, container); its worker starts with the background work. */
    val chapterMaintenance = ChapterMaintenanceModule(registry, stores, downloads, images.engine)

    /**
     * The folder of real-time conversion files: the backend's own, next to the image overflow folder;
     * with the development libvips command, a folder of the download directory its container mounts.
     */
    private val conversionsDirectory: Path =
        images.reach?.resolve(".real-time-conversions") ?: dataDirectory.toAbsolutePath().resolve("conversions")

    // Accounts and reading call into the library and tracker modules, built later, only when they run.
    val accounts =
        AccountModule(
            registry,
            stores,
            userRemoved = { library.automaticRemoval.userRemoved() },
            publicHost = runCatching { java.net.URI(publicUrl).host }.getOrNull().orEmpty(),
        )
    val reading =
        ReadingModule(
            registry,
            stores,
            sources,
            downloads,
            images.engine,
            conversionsDirectory,
            automaticRemoval = { library.automaticRemoval },
            trackerSync = { trackers.sync },
        )
    val library: LibraryModule = LibraryModule(registry, stores, sources, downloads, reading, clock)
    val trackers: TrackerModule = TrackerModule(registry, settings, stores, reading, library, proxies)
    val webhooks: WebhookModule = WebhookModule(registry, stores, publicBase, proxies)
    val imports = ChapterImportModule(registry, settings, stores, downloads, sources, downloadDirectory)
    val mihon = MihonModule(registry, settings, stores, sources, downloads, trackers, reading, library)
    val logs = LogModule(registry, stores, logBuffer)
    val opds = OpdsModule(registry, stores, downloads, reading, library)
    val backups = BackupModule(registry, stores, accounts, dataDirectory, APPLICATION_VERSION)
    val restore =
        RestoreModule(registry, settings, stores, sources, downloads, imports, accounts, backups, dataDirectory, downloadDirectory)

    /**
     * The single component of [type]: one built by a module, else one of the business persistence.
     * Used by tests, which never depend on how components are wired.
     */
    fun <T : Any> get(type: Class<T>): T =
        when {
            type.isInstance(stores.persistence) -> type.cast(stores.persistence)
            else -> registry.find(type) ?: stores.persistence.component(type)
        }

    inline fun <reified T : Any> get(): T = get(T::class.java)

    /** Additional resources closed with the components, before them (such as the event streams). */
    fun onClose(resource: AutoCloseable) {
        registry.add(resource)
    }

    companion object {
        /** The version of the running application, from the jar manifest; `development` outside a release jar. */
        val APPLICATION_VERSION: String = ApplicationComponents::class.java.`package`?.implementationVersion ?: "development"
    }

    override fun close() {
        registry.close()
        blocking.close()
        blockingExecutor.shutdownNow()
        // The pool closes last, after every component that could still use it.
        stores.persistence.close()
    }
}
