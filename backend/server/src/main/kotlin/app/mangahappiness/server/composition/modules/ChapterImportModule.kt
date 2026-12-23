package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.models.ImportLimits
import app.mangahappiness.application.services.ChapterAdoptionService
import app.mangahappiness.application.services.ChapterImportService
import app.mangahappiness.application.stores.ChapterImportSettingsStore
import app.mangahappiness.application.stores.ChapterImportStore
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.LocalChapterOutputAdoption
import app.mangahappiness.server.composition.ServerSettings
import app.mangahappiness.server.events.ImportEvents
import org.slf4j.LoggerFactory
import java.nio.file.Path

/** Chapter import: the shared pipeline that turns identified chapter files into downloaded chapters. */
class ChapterImportModule(
    registry: ComponentRegistry,
    settings: ServerSettings,
    stores: PersistenceModule,
    downloads: DownloadModule,
    sources: SourceModule,
    downloadDirectory: Path,
) {
    /** The revision of the imports the event stream tells curators and administrators. */
    val changes = ImportEvents()
    val files = registry.add(LocalChapterImportFiles(downloadDirectory.resolve("staging").resolve("imports")))

    /** The import pipeline that turns received files into an output, shared with restore. */
    val outputAdoption = registry.add(LocalChapterOutputAdoption(files, downloads.stagingFiles, downloads.chapterProcessor))
    val adoption =
        registry.add(
            ChapterAdoptionService(
                stores.downloaded,
                stores.settingsStore,
                outputAdoption,
                downloads.outputReader,
                downloads.chapterGuard,
                sourceLanguage = sources.service::language,
                folders = downloads.folders,
            ),
        )
    val service =
        registry.add(
            ChapterImportService(
                stores.stored<ChapterImportStore>(),
                files,
                adoption,
                stores.library,
                downloads.outputReader,
                ImportLimits(
                    maxItems = settings.int("manga.import.max-items", 1000),
                    expiryMillis = settings.long("manga.import.expiry-ms", 86_400_000),
                ),
                failed = { sessionId, failure ->
                    LoggerFactory
                        .getLogger(
                            ChapterImportService::class.java,
                        ).warn("Chapter import session {} stopped: {}", sessionId, failure.toString())
                },
                settings = stores.stored<ChapterImportSettingsStore>(),
                usernames = { id ->
                    stores.users
                        .user(id)
                        ?.username
                        ?.value
                },
                changed = changes::changed,
            ).also { it.recover() },
        )
}
