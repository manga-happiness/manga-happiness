package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.CatalogCacheSettingsStore
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.ChapterThumbnailStore
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.LibraryAutomationStore
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.application.stores.SettingsStore
import app.mangahappiness.application.stores.SourceCatalogStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import app.mangahappiness.server.composition.ServerSettings
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock

/**
 * The business database and the stores several modules share. Opening it migrates and validates
 * the schema, so a failure stops startup before any other module is built. The pool is closed by
 * [app.mangahappiness.server.composition.ApplicationComponents], after every other component.
 * Business records take their times, and admitted works the day of their first check, from [clock].
 */
class PersistenceModule(
    settings: ServerSettings,
    dataDirectory: Path,
    clock: Clock,
) {
    val persistence: BusinessPersistence =
        BusinessPersistence(
            url =
                settings.string("manga.sqlite.url", "").ifBlank {
                    val file = Files.createDirectories(dataDirectory).resolve("business.sqlite").toUri()
                    "jdbc:sqlite:$file?${settings.string("manga.sqlite.connection-options", "")}"
                },
            secretsKey = settings.string("manga.secrets-key", ""),
            coversDirectory = dataDirectory.resolve("library-covers"),
            poolMinimumIdle = settings.int("manga.sqlite.pool.minimum-idle", 1),
            poolMaximumSize = settings.int("manga.sqlite.pool.maximum-size", 4),
            migrationLocations = settings.list("manga.sqlite.migration-locations", listOf(BusinessPersistence.MIGRATIONS)),
            migrationPlaceholders = settings.prefixed("manga.sqlite.migration-placeholders."),
            now = clock::millis,
            zone = clock.zone,
        )

    /** A store or repository of the business database that only one module uses. */
    inline fun <reified T : Any> stored(): T = persistence.component()

    val queue: QueueStore = stored()
    val library: LibraryRepository = stored()
    val settingsStore: SettingsStore = stored()
    val cacheSettings: CatalogCacheSettingsStore = stored()
    val installations: SourceInstallationStore = stored()
    val catalog: SourceCatalogStore = stored()
    val categories: CategoryStore = stored()
    val covers: LibraryCoverStore = stored()
    val thumbnails: ChapterThumbnailStore = stored()
    val users: UserStore = stored()
    val personalLibrary: PersonalLibraryStore = stored()
    val progress: ReadingProgressStore = stored()
    val automation: LibraryAutomationStore = stored()
    val downloaded: DownloadedChapterStore = stored()
}
