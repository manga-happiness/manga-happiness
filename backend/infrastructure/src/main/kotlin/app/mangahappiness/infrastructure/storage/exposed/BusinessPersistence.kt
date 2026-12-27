package app.mangahappiness.infrastructure.storage.exposed

import app.mangahappiness.infrastructure.backup.BackupCoverFiles
import app.mangahappiness.infrastructure.backup.BackupFileFormat
import app.mangahappiness.infrastructure.backup.FileBackupArchives
import app.mangahappiness.infrastructure.backup.FileRestoreWorkspace
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupSnapshot
import app.mangahappiness.infrastructure.backup.sqlite.SqliteRestoreDatabase
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.security.SecretCipher
import app.mangahappiness.infrastructure.storage.FileChapterThumbnailStore
import app.mangahappiness.infrastructure.storage.FileLibraryCoverStore
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.exposed.adapters.AccountSecurityPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.BackupSettingsPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.CatalogPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.CategoryPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.ChallengeSolverSettingsPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.ChapterCheckPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.ChapterImportPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.ChapterImportSettingsPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.ChapterMaintenancePersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.ChapterThumbnailPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.ChapterUpdateEvents
import app.mangahappiness.infrastructure.storage.exposed.adapters.ChapterUpdatePersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.DomainEventWriter
import app.mangahappiness.infrastructure.storage.exposed.adapters.DownloadedChapterPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryAutomationPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryChapterRecords
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryCoverPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryUpdateErrorEvents
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryUpdateErrorPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.LogSettingsPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.MihonImportPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.OpdsSettingsPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.OutboundProxyPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.PersonalDownloadWebhookEvents
import app.mangahappiness.infrastructure.storage.exposed.adapters.PersonalLibraryPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.PublicStatePersistence
import app.mangahappiness.infrastructure.storage.exposed.adapters.QueueEventWriter
import app.mangahappiness.infrastructure.storage.exposed.adapters.QueuePersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.ReaderPreferencePersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.ReadingHistoryPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.ReadingProgressPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.RealTimeConversionPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.RepositoryHeaderPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.RepositoryRefreshPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.RunnerReleasePersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.RunnerSettingsPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.SecretKeyCheckPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.ServerWorkRemovalPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.SettingsPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.SourceCatalogPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.SourceInstallationPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.SourcePageDeliveryPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.TrackerClientPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.TrackerConnectionPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.TrackerLinkPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.UserPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.WebhookPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.WorkFolderEvents
import app.mangahappiness.infrastructure.storage.exposed.adapters.WorkFolderPersistenceAdapter
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import java.nio.file.Files
import java.nio.file.Path
import java.time.ZoneId

/**
 * The business SQLite of the application, composed without a framework. Opening it migrates the
 * schema with Flyway (validating the applied history first), compares the Exposed mapping with the
 * migrated schema, checks that the secrets key is the one that encrypted this database and sweeps
 * leftover cover and chapter thumbnail files. Any failure stops here, before a store is handed out or
 * the queue runs.
 */
class BusinessPersistence(
    url: String,
    secretsKey: String,
    coversDirectory: Path,
    poolMinimumIdle: Int = 1,
    poolMaximumSize: Int = 4,
    migrationLocations: List<String> = listOf(MIGRATIONS),
    now: () -> Long = System::currentTimeMillis,
    /** Values of `${name}` placeholders in migrations; only test fixture migrations use them. */
    migrationPlaceholders: Map<String, String> = emptyMap(),
    /** The zone of the calendar days the next chapter check of an admitted work is planned on. */
    zone: ZoneId = ZoneId.systemDefault(),
    /** Content-addressed chapter thumbnail files; next to the covers by default. */
    thumbnailsDirectory: Path = coversDirectory.resolveSibling("chapter-thumbnails"),
) : AutoCloseable {
    val dataSource: HikariDataSource

    val flyway: Flyway

    internal val db: BusinessDatabase

    internal val cipher: SecretCipher

    private val components: List<Any>

    init {
        require(poolMaximumSize > 0 && poolMinimumIdle in 0..poolMaximumSize) { "Invalid SQLite connection pool size" }
        cipher = SecretCipher.fromConfiguration(secretsKey)
        dataSource =
            HikariDataSource().apply {
                jdbcUrl = url
                minimumIdle = poolMinimumIdle
                maximumPoolSize = poolMaximumSize
            }
        try {
            flyway =
                Flyway
                    .configure()
                    .dataSource(dataSource)
                    .locations(*migrationLocations.toTypedArray())
                    .placeholders(migrationPlaceholders)
                    .baselineOnMigrate(false)
                    .cleanDisabled(true)
                    .validateOnMigrate(true)
                    .load()
            flyway.migrate()
            db = BusinessDatabase.connect(dataSource)
            SchemaMappingValidator(db.database).validate(BusinessTables.all)
            val secretKeyCheck = SecretKeyCheckPersistenceAdapter(db, cipher, now)
            secretKeyCheck.verify()
            val events = QueueEventWriter(now)
            val domainEvents = DomainEventWriter(now)
            val categories = CategoryPersistenceAdapter(db, now)
            val chapterUpdates = ChapterUpdateEvents(db)
            val updateErrors = LibraryUpdateErrorEvents(db)
            val folderEvents = WorkFolderEvents(db)
            val library =
                LibraryPersistenceAdapter(
                    db,
                    now,
                    chapters = LibraryChapterRecords(updates = chapterUpdates, zone = zone),
                    checkZone = zone,
                    errorEvents = updateErrors,
                    folderEvents = folderEvents,
                )
            library.fillReleaseDates()
            library.alignDownloads()
            val coverMetadata = LibraryCoverPersistenceAdapter(db)
            val covers = FileLibraryCoverStore(coversDirectory, coverMetadata).also { it.sweep() }
            val thumbnailMetadata = ChapterThumbnailPersistenceAdapter(db)
            val thumbnails = FileChapterThumbnailStore(thumbnailsDirectory, thumbnailMetadata).also { it.sweep() }
            components =
                listOf(
                    cipher,
                    secretKeyCheck,
                    events,
                    domainEvents,
                    chapterUpdates,
                    updateErrors,
                    categories,
                    library,
                    coverMetadata,
                    covers,
                    thumbnailMetadata,
                    thumbnails,
                    SettingsPersistenceAdapter(db, events),
                    ChapterImportPersistenceAdapter(db),
                    ChapterImportSettingsPersistenceAdapter(db),
                    RepositoryRefreshPersistenceAdapter(db),
                    UserPersistenceAdapter(db),
                    AccountSecurityPersistenceAdapter(db, cipher),
                    PublicStatePersistence(db, events, domainEvents).let { publicState ->
                        listOf(
                            publicState,
                            QueuePersistenceAdapter(
                                db,
                                events,
                                publicState,
                                now,
                                domainEvents,
                                PersonalDownloadWebhookEvents(categories, domainEvents),
                                chapterUpdates,
                                folderEvents = folderEvents,
                            ),
                        )
                    },
                    ServerWorkRemovalPersistenceAdapter(db, library, events, chapterUpdates),
                    ReaderPreferencePersistenceAdapter(db, now),
                    ReadingHistoryPersistenceAdapter(db),
                    ReadingProgressPersistenceAdapter(db, now),
                    TrackerConnectionPersistenceAdapter(db, cipher, now),
                    TrackerLinkPersistenceAdapter(db, now),
                    TrackerClientPersistenceAdapter(db, cipher, now),
                    RepositoryHeaderPersistenceAdapter(db, cipher, now),
                    SourceCatalogPersistenceAdapter(db),
                    SourceInstallationPersistenceAdapter(db, chapterUpdates),
                    OutboundProxyPersistenceAdapter(db, cipher, events),
                    SourcePageDeliveryPersistenceAdapter(db),
                    CatalogPersistenceAdapter(db),
                    PersonalLibraryPersistenceAdapter(db),
                    ChapterUpdatePersistenceAdapter(db),
                    ChapterCheckPersistenceAdapter(db, errorEvents = updateErrors),
                    LibraryUpdateErrorPersistenceAdapter(db, updateErrors),
                    LibraryAutomationPersistenceAdapter(db),
                    WebhookPersistenceAdapter(db, cipher),
                    ChallengeSolverSettingsPersistenceAdapter(db),
                    BackupSettingsPersistenceAdapter(db, cipher),
                    MihonImportPersistenceAdapter(db, cipher),
                    RunnerSettingsPersistenceAdapter(db),
                    RunnerReleasePersistenceAdapter(db),
                    LogSettingsPersistenceAdapter(db),
                    DownloadedChapterPersistenceAdapter(db, events, now, folderEvents),
                    WorkFolderPersistenceAdapter(db, folderEvents),
                    ChapterMaintenancePersistenceAdapter(db),
                    RealTimeConversionPersistenceAdapter(db),
                    OpdsSettingsPersistenceAdapter(db),
                ).flatMap { if (it is List<*>) it.filterNotNull() else listOf(it) }
        } catch (failure: Throwable) {
            dataSource.close()
            throw failure
        }
    }

    /** Backup files in [directory], snapshotting this database; keys derive through [hasher]'s limiter. */
    fun backupArchives(
        directory: Path,
        hasher: Argon2PasswordHasher,
        applicationVersion: String,
        now: () -> Long = System::currentTimeMillis,
        usableSpace: (Path) -> Long = { Files.getFileStore(it).usableSpace },
    ): FileBackupArchives =
        FileBackupArchives(
            directory,
            backupSnapshots,
            BackupFileFormat(hasher),
            applicationVersion,
            now,
            usableSpace,
            backupCovers,
        )

    /**
     * The restore work folder [directory] for this database: it reads the live database only for the
     * safety copy and migrates prepared copies with this database's Flyway configuration.
     */
    fun restoreWorkspace(
        directory: Path,
        downloadDirectory: Path,
        imports: LocalChapterImportFiles,
        hasher: Argon2PasswordHasher,
        now: () -> Long = System::currentTimeMillis,
    ): FileRestoreWorkspace =
        FileRestoreWorkspace(
            directory,
            downloadDirectory,
            imports,
            BackupFileFormat(hasher),
            SqliteRestoreDatabase(dataSource, flyway, cipher, now),
            cipher,
            now,
            backupCovers,
        )

    /** The snapshot adapter of this database, the only code allowed to copy it with native SQL. */
    internal val backupSnapshots: SqliteBackupSnapshot get() = SqliteBackupSnapshot(dataSource, cipher)

    private val backupCovers = BackupCoverFiles(coversDirectory)

    /** Applies one settings-page update. Runtime work and notices are registered for after the commit. */
    fun <T> writePageSettings(update: ((Any, () -> Unit) -> Unit) -> T): T = db.write { update(db::afterCommit) }

    /** The single component of [type]: a store, a repository or a persistence helper. */
    fun <T : Any> component(type: Class<T>): T {
        val matches = components.filter(type::isInstance)
        check(matches.size == 1) { "Expected one persistence component of ${type.name}, found ${matches.size}" }
        return type.cast(matches.single())
    }

    inline fun <reified T : Any> component(): T = component(T::class.java)

    /**
     * Closes the pool after the connections in use return, for at most [CLOSE_WAIT_MILLIS]: work that
     * was still finishing when the application stopped ends its transaction and releases the database
     * files instead of having its connection aborted.
     */
    override fun close() {
        val deadline = System.currentTimeMillis() + CLOSE_WAIT_MILLIS
        while ((dataSource.hikariPoolMXBean?.activeConnections ?: 0) > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(CLOSE_POLL_MILLIS)
        }
        dataSource.close()
    }

    companion object {
        const val MIGRATIONS = "classpath:db/migration"
        private const val CLOSE_WAIT_MILLIS = 5_000L
        private const val CLOSE_POLL_MILLIS = 20L

        /** The business database `business.sqlite` inside [directory], created when missing. */
        fun inDirectory(
            directory: Path,
            connectionOptions: String,
            secretsKey: String,
            poolMinimumIdle: Int = 1,
            poolMaximumSize: Int = 4,
            migrationLocations: List<String> = listOf(MIGRATIONS),
        ): BusinessPersistence {
            val path = Files.createDirectories(directory).resolve("business.sqlite")
            return BusinessPersistence(
                "jdbc:sqlite:${path.toUri()}?$connectionOptions",
                secretsKey,
                directory.resolve("library-covers"),
                poolMinimumIdle,
                poolMaximumSize,
                migrationLocations,
            )
        }
    }
}
