package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.services.RestoreService
import app.mangahappiness.server.composition.ServerSettings
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * Restore: the work folder next to the business database, the wizard and the orderly stop after a
 * restore is applied. [stopWork] is set once the background work starts; the process exits after
 * applying unless `manga.restore.exit-on-apply` is off (tests restart the server themselves).
 */
class RestoreModule(
    registry: ComponentRegistry,
    settings: ServerSettings,
    stores: PersistenceModule,
    sources: SourceModule,
    downloads: DownloadModule,
    imports: ChapterImportModule,
    accounts: AccountModule,
    backups: BackupModule,
    dataDirectory: Path,
    downloadDirectory: Path,
) {
    private val logger = LoggerFactory.getLogger(RestoreModule::class.java)

    /** Stops the queue loops and schedules; replaced by the running server. */
    @Volatile var stopWork: () -> Unit = {}

    private val exitOnApply = settings.boolean("manga.restore.exit-on-apply", true)

    val directory: Path = restoreDirectory(dataDirectory)

    private val workspace =
        registry.add(stores.persistence.restoreWorkspace(directory, downloadDirectory, imports.files, accounts.passwordHasher))

    val service =
        registry.add(
            RestoreService(
                workspace,
                sources.repositories,
                downloads.sourceLifecycle,
                sources.service,
                stores.settingsStore,
                imports.outputAdoption,
                backups.changes,
                stopWork = {
                    backups.service.pause()
                    stopWork()
                },
                shutdown = {
                    if (exitOnApply) {
                        logger.info("Restore applied; stopping so the next start swaps the database")
                        Thread {
                            Thread.sleep(EXIT_DELAY_MILLIS)
                            exitProcess(0)
                        }.apply { isDaemon = false }.start()
                    }
                },
                folderName = downloads.folders::nameFor,
            ),
        )

    companion object {
        private const val EXIT_DELAY_MILLIS = 1_000L

        fun restoreDirectory(dataDirectory: Path): Path = dataDirectory.resolve("restore")
    }
}
