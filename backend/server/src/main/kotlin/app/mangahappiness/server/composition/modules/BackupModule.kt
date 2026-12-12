package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.services.BackupService
import app.mangahappiness.application.stores.BackupSettingsStore
import app.mangahappiness.server.composition.ServerSettings
import app.mangahappiness.server.events.BackupEvents
import java.nio.file.Path

/** Backups: the files in the backup folder and the automatic schedule. */
class BackupModule(
    registry: ComponentRegistry,
    settings: ServerSettings,
    stores: PersistenceModule,
    accounts: AccountModule,
    dataDirectory: Path,
    applicationVersion: String,
) {
    val directory: Path =
        settings
            .string(
                "manga.backup-directory",
                "",
            ).ifBlank { dataDirectory.resolve("backups").toString() }
            .let(Path::of)
    val changes = registry.add(BackupEvents())
    private val archives = registry.add(stores.persistence.backupArchives(directory, accounts.passwordHasher, applicationVersion))
    val service = registry.add(BackupService(archives, stores.stored<BackupSettingsStore>(), changes))
}
