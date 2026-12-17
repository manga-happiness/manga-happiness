package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.TrackerProvider
import app.mangahappiness.application.services.OutboundProxyService
import app.mangahappiness.application.services.TrackerClientService
import app.mangahappiness.application.services.TrackerLibrarySyncService
import app.mangahappiness.application.services.TrackerService
import app.mangahappiness.application.services.TrackerSyncService
import app.mangahappiness.application.stores.TrackerClientStore
import app.mangahappiness.application.stores.TrackerConnectionStore
import app.mangahappiness.application.stores.TrackerLinkStore
import app.mangahappiness.domain.models.proxies.ProxyCategory
import app.mangahappiness.infrastructure.logging.MdcWorkLog
import app.mangahappiness.infrastructure.storage.MemoryTrackerAuthorizationStore
import app.mangahappiness.infrastructure.trackers.AniListTracker
import app.mangahappiness.infrastructure.trackers.KitsuTracker
import app.mangahappiness.infrastructure.trackers.MyAnimeListTracker
import app.mangahappiness.infrastructure.trackers.trackerHttpClient
import app.mangahappiness.server.composition.ServerSettings
import org.slf4j.LoggerFactory

/** Tracker providers, connections, client registration and progress sync. */
class TrackerModule(
    registry: ComponentRegistry,
    settings: ServerSettings,
    stores: PersistenceModule,
    reading: ReadingModule,
    library: LibraryModule,
    proxies: OutboundProxyService,
) {
    private val clientStore: TrackerClientStore = stores.stored()
    val http = registry.add(trackerHttpClient { proxies.route(ProxyCategory.TRACKERS) })

    /**
     * An OAuth provider is available only with the client administrators registered. The service
     * addresses default to the real services; deployments never change them, the integrated tests
     * point them at simulated trackers.
     */
    private val providers: List<TrackerProvider> =
        listOf(
            registry.add(
                MyAnimeListTracker(
                    { clientStore.client("myanimelist") },
                    settings.string("manga.trackers.myanimelist.auth-base", "https://myanimelist.net/v1/oauth2"),
                    settings.string("manga.trackers.myanimelist.api-base", "https://api.myanimelist.net/v2"),
                    http = http,
                ),
            ),
            registry.add(AniListTracker({ clientStore.client("anilist") }, http = http)),
            registry.add(
                KitsuTracker(
                    settings.string("manga.trackers.kitsu.api-base", "https://kitsu.app/api/edge"),
                    settings.string("manga.trackers.kitsu.token-url", "https://kitsu.app/api/oauth/token"),
                    http = http,
                ),
            ),
        )

    /** Changes of read counters and the periodic library synchronization, under their own logger. */
    private val log = MdcWorkLog(LoggerFactory.getLogger("app.mangahappiness.trackers"))
    val service = registry.add(TrackerService(providers, stores.stored<TrackerConnectionStore>(), MemoryTrackerAuthorizationStore()))
    val clients = registry.add(TrackerClientService(providers, clientStore))
    val sync: TrackerSyncService =
        registry.add(
            TrackerSyncService(
                service,
                stores.stored<TrackerLinkStore>(),
                reading.readingProgress,
                stores.progress,
                stores.library,
                markedRead = { user, chapters, fromTracker -> library.automaticRemoval.markedRead(user, chapters, fromTracker) },
                log = log,
                username = { id ->
                    stores.users
                        .user(id)
                        ?.username
                        ?.value
                },
            ),
        )
    val librarySync: TrackerLibrarySyncService =
        registry.add(
            TrackerLibrarySyncService(service, stores.stored<TrackerLinkStore>(), sync, stores.library, stores.personalLibrary, log = log),
        )
}
