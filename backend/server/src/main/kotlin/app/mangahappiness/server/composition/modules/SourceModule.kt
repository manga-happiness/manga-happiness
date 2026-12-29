package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.models.AutomaticSourceUpdates
import app.mangahappiness.application.services.BrowserAccessService
import app.mangahappiness.application.services.ChallengeSolverService
import app.mangahappiness.application.services.ChapterThumbnailService
import app.mangahappiness.application.services.LibraryCoverService
import app.mangahappiness.application.services.OutboundProxyService
import app.mangahappiness.application.services.OutboundProxyTester
import app.mangahappiness.application.services.RepositoryRefreshCoordinator
import app.mangahappiness.application.services.RunnerAdministrationService
import app.mangahappiness.application.services.RunnerScheduledNeedService
import app.mangahappiness.application.services.RuntimeCompatibilityService
import app.mangahappiness.application.services.SourcePageDeliveryService
import app.mangahappiness.application.services.SourceRepositoryService
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.stores.ChallengeSolverSettingsStore
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.application.stores.RepositoryHeaderStore
import app.mangahappiness.application.stores.RepositoryRefreshStore
import app.mangahappiness.application.stores.RunnerReleaseStore
import app.mangahappiness.application.stores.RunnerSettingsStore
import app.mangahappiness.application.stores.SourcePageDeliveryStore
import app.mangahappiness.domain.models.proxies.ProxyCategory
import app.mangahappiness.domain.models.runner.InstalledManifestVersion
import app.mangahappiness.domain.services.BrowserUserAgentBusinessService
import app.mangahappiness.infrastructure.distribution.FileSourcePackageStore
import app.mangahappiness.infrastructure.distribution.HttpSourceRepositoryDistribution
import app.mangahappiness.infrastructure.distribution.PackageArchiveStaging
import app.mangahappiness.infrastructure.distribution.RepositoryHeaderRecords
import app.mangahappiness.infrastructure.distribution.SqliteRepositoryHeaderStore
import app.mangahappiness.infrastructure.http.HttpOutboundProxyProbe
import app.mangahappiness.infrastructure.runtime.RunnerTunables
import app.mangahappiness.infrastructure.runtime.RuntimeSourceAdapter
import app.mangahappiness.infrastructure.runtime.RuntimeSourcePackageAdapter
import app.mangahappiness.infrastructure.runtime.browser.VncBrowserTransport
import app.mangahappiness.infrastructure.runtime.client.RunnerClient
import app.mangahappiness.infrastructure.runtime.client.RunnerOperations
import app.mangahappiness.infrastructure.runtime.images.DownloadStagingTargets
import app.mangahappiness.infrastructure.runtime.images.ImageOperationBuffers
import app.mangahappiness.infrastructure.runtime.images.ImageOverflowStore
import app.mangahappiness.infrastructure.runtime.process.RunnerLaunch
import app.mangahappiness.infrastructure.runtime.process.RunnerPackageVerifier
import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisor
import app.mangahappiness.infrastructure.runtime.process.SystemRunnerProcessLauncher
import app.mangahappiness.infrastructure.runtime.releases.RunnerReleaseHttp
import app.mangahappiness.infrastructure.runtime.releases.RunnerReleaseManager
import app.mangahappiness.infrastructure.runtime.releases.RunnerReleaseManifests
import app.mangahappiness.infrastructure.runtime.solver.ProcessSolverBridge
import app.mangahappiness.infrastructure.runtime.solver.SolverProcessSettings
import app.mangahappiness.infrastructure.storage.MemoryTransientCatalog
import app.mangahappiness.server.composition.ServerSettings
import app.mangahappiness.server.events.SourceManagementEvents
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.concurrent.Executors

/**
 * The source runner, repository distribution and installed packages, and the source, catalog and
 * browser access use cases built on them.
 */
class SourceModule(
    registry: ComponentRegistry,
    settings: ServerSettings,
    stores: PersistenceModule,
    dataDirectory: Path,
    /** The business volume, whose `source-packages/` and `runner/` the runner reads. */
    businessDirectory: Path,
    proxies: OutboundProxyService,
    /** Starts the source updates of a scheduled run; the lifecycle it needs is built with the downloads. */
    automaticUpdates: () -> AutomaticSourceUpdates,
    nextChapterCheck: () -> Long? = { null },
) {
    /** Revisions of source management, observed by the event stream. */
    val changes = registry.add(SourceManagementEvents())

    // Repository distribution and the installed package files.
    val distribution =
        registry.add(
            HttpSourceRepositoryDistribution(
                settings.boolean("manga.allow-local-distribution", false),
                settings.string("manga.distribution-file-root", "").takeIf(String::isNotBlank)?.let(Path::of),
                route = { proxies.route(ProxyCategory.REPOSITORIES) },
            ),
        )
    val repositoryHeaders: RepositoryHeaderStore =
        registry.add(SqliteRepositoryHeaderStore(stores.stored<RepositoryHeaderRecords>(), distribution::validateHeaders))
    val packageStaging =
        registry.add(
            PackageArchiveStaging(dataDirectory.toAbsolutePath().resolve("distribution-staging"), distribution, repositoryHeaders).also {
                it.recover(
                    stores.installations
                        .operations()
                        .filterNot { operation ->
                            operation.phase.terminal
                        }.map { operation -> operation.id },
                )
            },
        )
    private val packagesRoot = businessDirectory.toAbsolutePath().resolve("source-packages")
    val packages = registry.add(FileSourcePackageStore(packagesRoot, packageStaging))

    // The runner: a child process started on demand, spoken to over stdio.
    private val launch =
        RunnerLaunch.of(settings.string("manga.runner-command", "")).also {
            if (it.missingLauncher()) {
                logger.warn(
                    "The runner launcher of the application image is absent; outside the image set " +
                        "MANGA_RUNNER_COMMAND (see CONTRIBUTING.md), otherwise sources stay unavailable",
                )
            }
        }
    private val runtimeDirectory = Path.of(settings.string("manga.runtime-directory", "data/runtime")).toAbsolutePath()

    /** Runner settings of "Configurações do servidor", read by the supervisor, solver and image buffers. */
    val runnerTunables = RunnerTunables(stores.stored<RunnerSettingsStore>())

    /**
     * Runner releases: the start command of each generation (the active release or the bundled
     * runner; the development command disables releases) and the update actions.
     */
    private val releaseConfiguration = RunnerReleaseSettings.configuration(settings, businessDirectory)
    val proxyTester = OutboundProxyTester(proxies, HttpOutboundProxyProbe(releaseConfiguration.apiBase))
    val releaseHttp = RunnerReleaseHttp(releaseConfiguration, route = { proxies.route(ProxyCategory.RUNNER_RELEASES) })
    val runnerReleases =
        registry.add(
            RunnerReleaseManager(
                releaseConfiguration,
                stores.stored<RunnerReleaseStore>(),
                launch,
                http = releaseHttp,
                installed = {
                    stores.installations.installations().map {
                        InstalledManifestVersion(it.sourceId, it.source.descriptor.name, it.source.manifestVersion)
                    }
                },
            ).also { it.prepare() },
        )

    /** Reader images beyond their memory window spill here; leftovers of a previous process are deleted now. */
    private val imageOverflow =
        ImageOverflowStore(
            dataDirectory.toAbsolutePath().resolve("runner-image-overflow"),
        ) { runnerTunables.imageBuffers().overflowQuotaBytes }
            .also { it.prepare() }

    /**
     * Download job staging, set by the download module: announced downloads stream straight into
     * their job staging file.
     */
    @Volatile var downloadTargets: DownloadStagingTargets = DownloadStagingTargets { null }

    /** Background images no download announced are written here as they arrive. */
    private val downloadStaging =
        ImageOverflowStore(dataDirectory.toAbsolutePath().resolve("runner-download-staging")) { Long.MAX_VALUE }.also { it.prepare() }
    private val imageBuffers = ImageOperationBuffers(imageOverflow, runnerTunables::imageBuffers)
    private val imageWatchdog =
        registry.add(Executors.newSingleThreadScheduledExecutor { Thread(it, "runner-image-watchdog").apply { isDaemon = true } }).also {
            imageBuffers.startWatchdog(it)
        }
    val operations = RunnerOperations(imageBuffers, downloadStaging, downloads = { downloadTargets.open(it) })

    /** Solver tunables; the runner settings screen persists them (defaults until then). */
    var solverSettings: () -> SolverProcessSettings = runnerTunables::solver

    /**
     * The challenge solver queue: one solver process per slot, started with the runner's command
     * plus `solver`. Its slot limit follows the saved challenge-solver limit (1 until one is applied).
     */
    val solver: ProcessSolverBridge =
        registry
            .add(
                ProcessSolverBridge(
                    runnerReleases,
                    SystemRunnerProcessLauncher(),
                    runtimeDirectory,
                    settings = { solverSettings() },
                ),
            ).also { it.start() }

    /**
     * The User-Agent of the challenge browser, the Chromium of the image, which every source shares unless an
     * administrator gave it one of its own or it uses the solution of a solver, whose cookies only work with the solver's.
     */
    val browserUserAgent: String =
        RunnerReleaseManifests.engines(releaseConfiguration.engines)?.let { BrowserUserAgentBusinessService.chrome(it.chromium) }
            ?: BrowserUserAgentBusinessService.FALLBACK
    private val pageDeliveries = stores.stored<SourcePageDeliveryStore>()
    val supervisor: RunnerSupervisor =
        registry
            .add(
                RunnerSupervisor(
                    runnerReleases,
                    SystemRunnerProcessLauncher(),
                    runtimeDirectory,
                    packagesRoot,
                    operations,
                    scheduledNeeds = RunnerScheduledNeedService(stores.queue, nextChapterCheck),
                    solver = solver,
                    settings = runnerTunables::process,
                    sourceRoutes = proxies::sourceRoutes,
                    userAgent = browserUserAgent,
                    pageDeliverySources = pageDeliveries::pageDeliverySources,
                ),
            ).also { it.start() }

    /** Whether a solver may deliver the pages of each source when its site refuses the server. */
    val pageDelivery =
        registry.add(
            SourcePageDeliveryService(pageDeliveries, stores.installations, supervisor::severalSolvers, supervisor::pageDeliveryChanged),
        )
    private val verifier =
        RunnerPackageVerifier(
            runnerReleases,
            SystemRunnerProcessLauncher(),
            packagesRoot,
            runtimeDirectory,
        )
    val packageRuntime = registry.add(RuntimeSourcePackageAdapter(packages, stores.installations, verifier, supervisor))
    val client = RunnerClient(supervisor, operations, packageRuntime::revision, stores.settingsStore::preferences)
    val runtime =
        registry.add(
            RuntimeSourceAdapter(
                client,
                packageRuntime::installedSources,
                supervisor::compatibility,
                solverLimitChanged = solver::limit,
                sharedUserAgent = { browserUserAgent },
            ),
        )
    val repositories =
        registry.add(
            SourceRepositoryService(
                stores.catalog,
                distribution,
                repositoryHeaders,
                installedVersion = {
                    stores.installations
                        .installation(it)
                        ?.source
                        ?.descriptor
                        ?.version
                },
                changes = changes,
                activeSdk = supervisor::sdkVersion,
            ),
        )

    /** Scheduled and manual refreshes of every repository index; the scheduled ones also update the installed sources. */
    val repositoryRefreshes =
        registry.add(RepositoryRefreshCoordinator(stores.stored<RepositoryRefreshStore>(), repositories, automaticUpdates))

    // Sources, catalog and covers.
    val runtimeCompatibility = registry.add(RuntimeCompatibilityService(runtime))
    val challengeSolver = registry.add(ChallengeSolverService(stores.stored<ChallengeSolverSettingsStore>(), runtime))
    val libraryCovers = registry.add(LibraryCoverService(runtime, stores.library, stores.covers))
    val service =
        registry.add(
            SourceService(
                runtime,
                stores.settingsStore,
                MemoryTransientCatalog(),
                stores.queue,
                library = stores.library,
                cacheSettings = stores.cacheSettings,
                installations = stores.installations,
                covers = libraryCovers,
                leases = supervisor,
                checks = stores.stored<ChapterCheckStore>(),
            ),
        )

    /** Chapter thumbnails of a work's list: stored for library works, live for catalog works. */
    val chapterThumbnails =
        registry.add(
            ChapterThumbnailService(
                runtime,
                stores.library,
                stores.thumbnails,
                { sourceId, mangaId -> service.cachedDetails(sourceId, mangaId) },
            ),
        )

    /** The "Runner" tab: settings, process state and restart, releases and the update policy. */
    val runnerAdministration =
        registry.add(
            RunnerAdministrationService(
                stores.stored<RunnerSettingsStore>(),
                runnerReleases,
                supervisor,
                browserUserAgent = browserUserAgent,
                // Without this, an attempt right after a save could still use the previous list of solvers.
                saved = runnerTunables::invalidate,
            ),
        )

    // Human intervention: noVNC bridged straight to the RFB unix socket of the solver's display.
    val browserTransport = registry.add(VncBrowserTransport(solver))
    val browserAccess = registry.add(BrowserAccessService(service, runtime, browserTransport))

    private companion object {
        val logger = LoggerFactory.getLogger(SourceModule::class.java)
    }
}
