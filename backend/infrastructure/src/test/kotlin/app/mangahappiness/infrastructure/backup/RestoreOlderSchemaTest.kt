package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.LibraryFilterScope
import app.mangahappiness.application.models.LibraryFilters
import app.mangahappiness.application.models.PersonalLibrarySort
import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.RunnerSettingsStore
import app.mangahappiness.application.stores.SourcePageDeliveryStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.progress.ChapterStatus
import app.mangahappiness.domain.models.runner.ChallengeSolver
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.domain.models.runner.SolverService
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import app.mangahappiness.infrastructure.storage.exposed.adapters.StoredLibraryFilters
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryPreferencesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import app.mangahappiness.infrastructure.storage.installFixtureSource
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A backup from before a later migration restores with the values that migration gives existing rows. */
@WithPersistence
class RestoreOlderSchemaTest {
    @TempDir lateinit var directory: Path

    private val ana = "00000000-0000-4000-8000-000000000001"

    /** The server's schema: the migrations plus a test migration the backup does not have, and its accounts. */
    private val locations = listOf(BusinessPersistence.MIGRATIONS, "classpath:db/restore-older-schema", "classpath:db/backup-fixture")

    @Test
    fun `a settings backup of the previous schema is migrated before it is restored`() {
        // The live server saved its own value after the test migration ran.
        val fixture = PersistenceFixture(directory.resolve("business.sqlite"), locations)
        fixture.bean<RunnerSettingsStore>().saveRunnerSettings(RunnerSettings(workers = 2, onlineImagesPerReading = 7))

        // A settings backup written by a server whose schema stopped at V1.
        val old = directory.resolve("old.sqlite")
        Flyway
            .configure()
            .dataSource("jdbc:sqlite:${old.toAbsolutePath()}", null, null)
            .locations(*locations.toTypedArray())
            .target("1")
            .load()
            .migrate()
        assertEquals(listOf(listOf("1")), SqliteBackupDatabase.rows(old, "flyway_schema_history", listOf("version")))

        val restored = restore(fixture, old, "1", setOf(BackupGroup.SETTINGS.id), "restore")
        assertEquals(listOf(listOf("3")), SqliteBackupDatabase.rows(restored, "runner_settings", listOf("workers")))
    }

    @Test
    fun `the solvers of a backup replace the list, and the single one of an older backup becomes its first`() {
        val locations = locations + "classpath:db/single-solver"
        val fixture = PersistenceFixture(directory.resolve("business.sqlite"), locations)
        val store = fixture.bean<RunnerSettingsStore>()
        val solvers =
            listOf(
                ChallengeSolver("trawl", "trawl", "http://trawl:8191", service = SolverService.TRAWL),
                ChallengeSolver("flare", "FlareSolverr", "http://flaresolverr:8191", timeoutSeconds = 30),
            )
        store.saveRunnerSettings(RunnerSettings(workers = 2, solvers = solvers))
        val groups = setOf(BackupGroup.SETTINGS)
        val snapshot = directory.resolve("snapshot.sqlite")
        val schema =
            fixture.persistence.backupSnapshots
                .snapshot(snapshot, groups)
                .schemaVersion
        // The live server moved one, changed the other and added a third after the backup.
        store.saveRunnerSettings(
            RunnerSettings(
                workers = 2,
                solvers = listOf(solvers[1].copy(enabled = false), ChallengeSolver("new", "New", "http://new:8191"), solvers[0]),
            ),
        )

        fun list(database: Path) =
            SqliteBackupDatabase
                .rows(
                    database,
                    "challenge_solvers",
                    listOf("position", "name", "url", "enabled", "timeout_seconds", "service", "passes_site_checks"),
                ).sortedBy { it[0] }
        val restored = restore(fixture, snapshot, schema, groups.map { it.id }.toSet(), "current-restore")
        assertEquals(
            listOf(
                listOf("0", "trawl", "http://trawl:8191", "1", "60", "TRAWL", "1"),
                listOf("1", "FlareSolverr", "http://flaresolverr:8191", "1", "30", "FLARESOLVERR", "0"),
            ),
            list(restored),
        )

        val old = directory.resolve("single-solver.sqlite")
        Flyway
            .configure()
            .dataSource("jdbc:sqlite:${old.toAbsolutePath()}", null, null)
            .locations(*locations.toTypedArray())
            .target("20.1")
            .load()
            .migrate()
        val upgraded = restore(fixture, old, "20.1", groups.map { it.id }.toSet(), "old-restore")
        assertEquals(listOf(listOf("0", "FlareSolverr", "http://flaresolverr:8191/v1", "1", "90", "FLARESOLVERR", "0")), list(upgraded))
    }

    @Test
    fun `the sources whose pages a solver may deliver return with the sources of the backup`() {
        val fixture = PersistenceFixture(directory.resolve("business.sqlite"), locations)
        val store = fixture.bean<SourcePageDeliveryStore>()
        for (source in listOf("kept", "restored", "later")) fixture.installFixtureSource(source)
        for (source in listOf("kept", "restored")) store.savePageDelivery(source, true)
        val groups = setOf(BackupGroup.SOURCES)
        val snapshot = directory.resolve("snapshot.sqlite")
        val schema =
            fixture.persistence.backupSnapshots
                .snapshot(snapshot, groups)
                .schemaVersion
        store.savePageDelivery("restored", false)
        store.savePageDelivery("later", true)
        val restored = restore(fixture, snapshot, schema, groups.map { it.id }.toSet(), "delivery-restore")
        assertEquals(
            listOf("kept", "restored"),
            SqliteBackupDatabase.rows(restored, "source_page_delivery", listOf("source_id")).map { it.single() }.sortedBy { it },
        )
    }

    @Test
    fun `old backups get empty filter preferences and current backups restore both scopes`() {
        val fixture = PersistenceFixture(directory.resolve("business.sqlite"))
        val users = fixture.bean<UserStore>()
        val bia = "00000000-0000-4000-8000-000000000002"
        users.create(User(ana, Username.parse("ana"), UserRole.ADMIN, false, 1, 1, 1), "hash")
        users.create(User(bia, Username.parse("bia"), UserRole.READER, false, 1, 1, 1), "hash")
        val store = fixture.bean<PersonalLibraryStore>()
        val personal = LibraryFilters(statuses = emptySet(), sort = PersonalLibrarySort.TITLE_DESC, hideNsfw = false)
        val server = LibraryFilters(statuses = setOf(ChapterStatus.STARTED), serverCategoryIds = setOf("UNCATEGORIZED"))
        val groups = setOf(BackupGroup.USERS, BackupGroup.SERVER_LIBRARY, BackupGroup.PERSONAL_LIBRARIES)
        val groupIds = groups.map { it.id }.toSet()
        store.setAutoAdd(ana, true)
        store.setAutoAdd(bia, true)
        store.saveFilters(ana, LibraryFilterScope.PERSONAL, personal)
        store.saveFilters(ana, LibraryFilterScope.SERVER, server)

        val current = directory.resolve("current.sqlite")
        val snapshot = fixture.persistence.backupSnapshots.snapshot(current, groups)
        val currentRestore = restore(fixture, current, snapshot.schemaVersion, groupIds, "current-restore")
        val old = directory.resolve("before-library-filters.sqlite")
        Flyway
            .configure()
            .dataSource("jdbc:sqlite:${old.toAbsolutePath()}", null, null)
            .locations(BusinessPersistence.MIGRATIONS)
            .target("4")
            .load()
            .migrate()
        transaction(Database.connect("jdbc:sqlite:${old.toUri()}?foreign_keys=on")) {
            UsersTable.insert {
                it[id] = 1
                it[publicId] = ana
                it[username] = "ana"
                it[passwordHash] = "hash"
                it[role] = "admin"
                it[disabled] = 0
                it[language] = "auto"
                it[createdAt] = 1
                it[updatedAt] = 1
                it[passwordChangedAt] = 1
                it[hideNsfwOpds] = true
            }
            UserLibraryPreferencesTable.insert {
                it[userId] = 1
                it[autoAdd] = true
            }
        }
        val oldRestore = restore(fixture, old, "4", groupIds, "old-restore")

        fun filters(database: Path) =
            SqliteBackupDatabase
                .rows(database, "user_library_preferences", listOf("user_id", "auto_add", "personal_filters_json", "server_filters_json"))
                .first { it[0] == "1" && it[1] == "1" }
                .drop(2)
                .map(StoredLibraryFilters::decode)

        assertEquals(listOf(personal, server), filters(currentRestore))
        assertEquals(listOf(LibraryFilters(), LibraryFilters()), filters(oldRestore))
        transaction(Database.connect("jdbc:sqlite:${currentRestore.toUri()}?foreign_keys=on")) {
            UsersTable.deleteWhere { publicId eq ana }
        }
        val remaining =
            SqliteBackupDatabase.rows(currentRestore, "user_library_preferences", listOf("personal_filters_json", "server_filters_json"))
        assertEquals(listOf(listOf(null, null)), remaining)
    }

    private fun restore(
        fixture: PersistenceFixture,
        database: Path,
        schema: String,
        groups: Set<String>,
        name: String,
    ): Path {
        val hasher = Argon2PasswordHasher()
        val body = directory.resolve("$name.zip")
        ZipOutputStream(Files.newOutputStream(body)).use { zip ->
            zip.putNextEntry(ZipEntry(FileBackupArchives.DATABASE_ENTRY))
            Files.newInputStream(database).use { it.copyTo(zip) }
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(FileBackupArchives.SOURCES_ENTRY))
            zip.write("[]".toByteArray())
            zip.closeEntry()
        }
        val file = directory.resolve("$name${BackupFileFormat.EXTENSION}")
        BackupFileFormat(hasher).write(
            file,
            BackupHeader("1.0.0", schema, 1, "MANUAL", groups.toList(), encrypted = false),
            body,
            null,
        )

        val workspace =
            fixture.persistence.restoreWorkspace(
                directory.resolve(name),
                directory.resolve("downloads"),
                LocalChapterImportFiles(directory.resolve("downloads/staging/imports")),
                hasher,
            )
        workspace.begin("session", keepDownloads = false, createdAt = 1)
        Files.newInputStream(file).use { workspace.receive(it, Long.MAX_VALUE) }
        val prepared = workspace.prepare(null, ana)
        workspace.apply(
            RestorePlan(
                works = prepared.works,
                installedSources = emptyList(),
                keepDownloads = false,
                linked = emptyList(),
                adopted = emptyList(),
                reassigned = emptyList(),
                deletions = emptyList(),
                report = RestoreReport(1, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), 0, 0, emptyList()),
                groups = groups,
                options = RestoreOptions(),
                downloads = false,
                listedSources = emptyList(),
            ),
        )
        return directory.resolve(name).resolve(RestoreSwap.INCOMING)
    }
}
