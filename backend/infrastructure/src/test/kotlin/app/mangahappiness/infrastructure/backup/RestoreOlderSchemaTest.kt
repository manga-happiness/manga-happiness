package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.stores.RunnerSettingsStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.flywaydb.core.Flyway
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
