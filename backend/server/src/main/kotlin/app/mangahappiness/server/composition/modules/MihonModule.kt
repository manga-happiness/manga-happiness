package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.MihonSourceInstaller
import app.mangahappiness.application.services.MihonExportService
import app.mangahappiness.application.services.MihonImportService
import app.mangahappiness.application.stores.MihonImportStore
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.ReadingHistoryStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.application.stores.TrackerLinkStore
import app.mangahappiness.domain.models.source.repository.RepositoryOffer
import app.mangahappiness.infrastructure.mihon.TachibkCodec
import app.mangahappiness.server.composition.ServerSettings
import org.slf4j.LoggerFactory

/** Mihon backup interoperability: personal and server imports and the personal export. */
class MihonModule(
    registry: ComponentRegistry,
    settings: ServerSettings,
    stores: PersistenceModule,
    sources: SourceModule,
    downloads: DownloadModule,
    trackers: TrackerModule,
    reading: ReadingModule,
    library: LibraryModule,
) {
    private val codec = TachibkCodec()

    /** Installation limited to the offers a server import session suggested, through the ordinary service. */
    private val installer =
        object : MihonSourceInstaller {
            override fun offers(): List<RepositoryOffer> = sources.repositories.offers()

            override fun install(
                offerId: String,
                catalogRevision: Long,
                operationId: String,
            ): String = downloads.sourceLifecycle.install(offerId, catalogRevision, operationId).id
        }

    val imports =
        registry.add(
            MihonImportService(
                stores.stored<MihonImportStore>(),
                codec,
                sources.runtime,
                sources.service,
                stores.stored<PersonalLibraryStore>(),
                stores.stored<ReadingProgressStore>(),
                stores.stored<TrackerLinkStore>(),
                trackers.service,
                installer,
                reading.history,
                maxFileBytes = settings.long("manga.mihon.max-bytes", 256L * 1024 * 1024),
                coverUrl = { library.management.libraryCoverUrl(it) },
                metadata = library.metadata,
                failed = { sessionId, failure ->
                    LoggerFactory
                        .getLogger(
                            MihonImportService::class.java,
                        ).warn("Mihon import session {} stopped: {}", sessionId, failure.javaClass.simpleName)
                },
            ).also { it.recover() },
        )

    val export =
        registry.add(
            MihonExportService(
                codec,
                sources.runtime,
                sources.service,
                stores.stored<PersonalLibraryStore>(),
                stores.stored<ReadingProgressStore>(),
                stores.stored<TrackerLinkStore>(),
                trackers.service,
                stores.stored<ReadingHistoryStore>(),
            ),
        )
}
