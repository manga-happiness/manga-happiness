package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.services.OpdsService
import app.mangahappiness.application.services.OpdsSettingsService
import app.mangahappiness.application.services.ReadableChapters
import app.mangahappiness.application.stores.NsfwPreferenceStore
import app.mangahappiness.application.stores.OpdsSettingsStore
import app.mangahappiness.application.stores.RealTimeConversionStore

/**
 * The OPDS 1.2 catalog with OPDS-PSE: whether the server serves it, and the feeds and page stream of
 * each key owner's personal library, which read the same verified downloads as the reading API and
 * record progress through the reading module.
 */
class OpdsModule(
    registry: ComponentRegistry,
    stores: PersistenceModule,
    downloads: DownloadModule,
    reading: ReadingModule,
    library: LibraryModule,
) {
    val settings = registry.add(OpdsSettingsService(stores.stored<OpdsSettingsStore>()))

    val service =
        registry.add(
            OpdsService(
                ReadableChapters(stores.library, stores.downloaded, downloads.outputReader, stores.personalLibrary, reading.conversion),
                stores.library,
                stores.personalLibrary,
                stores.covers,
                reading.readingProgress,
                reading.history,
                library.chapterUpdates,
                stores.stored<NsfwPreferenceStore>(),
                reading.conversion,
                reading.readahead,
                removal = { library.automaticRemoval },
                openingTtl = { stores.cacheSettings.catalogCacheSettings().detailsTtlMinutes * 60_000L },
                archives = downloads.archives,
                convertArchives = { stores.stored<RealTimeConversionStore>().settings().convertOpdsArchives },
            ),
        )
}
