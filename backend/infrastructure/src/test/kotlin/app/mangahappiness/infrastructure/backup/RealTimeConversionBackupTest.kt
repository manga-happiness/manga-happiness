package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.RealTimeConversionRuleEdit
import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.stores.OpdsSettingsStore
import app.mangahappiness.application.stores.RealTimeConversionStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.image.ImageOriginScope
import app.mangahappiness.domain.models.image.RealTimeConversionRule
import app.mangahappiness.domain.models.image.RealTimeConversionTarget
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.backup.sqlite.SqliteGroupMerge
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** The real-time conversion rules and their limit travel with "Configurações do servidor", and only with it. */
@WithPersistence
class RealTimeConversionBackupTest {
    @TempDir lateinit var directory: Path

    private val ana = "00000000-0000-4000-8000-000000000001"

    private val apiJpeg =
        RealTimeConversionRule(
            true,
            setOf(ImageConsumer.READING_API),
            ImageOriginScope.ALL,
            RealTimeConversionTarget.Convert(ImageConversionTarget(ImageEncoding.Jpeg(90), setOf(ImageFormat.WEBP))),
        )
    private val readerWebp =
        RealTimeConversionRule(
            true,
            ImageConsumer.entries.toSet(),
            ImageOriginScope.ONLINE_ONLY,
            RealTimeConversionTarget.Convert(ImageConversionTarget(ImageEncoding.Webp(80), setOf(ImageFormat.AVIF, ImageFormat.PNG))),
        )
    private val keep =
        RealTimeConversionRule(false, setOf(ImageConsumer.WEB_READER), ImageOriginScope.ALL, RealTimeConversionTarget.DoNotConvert)

    private val live: Path get() = directory.resolve("business.sqlite")

    private fun fixture() = PersistenceFixture(live, listOf(BusinessPersistence.MIGRATIONS, "classpath:db/backup-fixture"))

    /**
     * The rules of the database at [path] in order, each with its consumers and filter, and the settings
     * row: what a restore must carry, independent of the numeric ids.
     */
    private fun described(path: Path): Pair<List<List<String?>>, List<String?>> {
        val rules =
            SqliteBackupDatabase.rows(
                path,
                "real_time_conversion_rules",
                listOf("id", "stable_key", "position", "enabled", "origin", "target_format", "quality", "revision"),
            )
        val consumers = SqliteBackupDatabase.rows(path, "real_time_conversion_rule_consumers", listOf("rule_id", "consumer"))
        val sources = SqliteBackupDatabase.rows(path, "real_time_conversion_rule_sources", listOf("rule_id", "format"))
        val ordered =
            rules.sortedBy { it[2]!!.toInt() }.map { rule ->
                rule.drop(1) +
                    consumers
                        .filter { it[0] == rule[0] }
                        .map { it[1] }
                        .sortedBy { it }
                        .joinToString("+") +
                    sources
                        .filter { it[0] == rule[0] }
                        .map { it[1] }
                        .sortedBy { it }
                        .joinToString("+")
            }
        val settings =
            SqliteBackupDatabase
                .rows(
                    path,
                    "real_time_conversion_settings",
                    listOf("id", "list_revision", "conversion_slots"),
                ).single()
        return ordered to settings
    }

    @Test
    fun `a settings restore brings back the backup's rules and limit`() {
        val hasher = Argon2PasswordHasher()
        val fixture = fixture()
        val store = fixture.bean<RealTimeConversionStore>()
        val saved = store.replace(0, listOf(apiJpeg, readerWebp).map { RealTimeConversionRuleEdit(null, it) }, 3, false)
        fixture.bean<OpdsSettingsStore>().saveOpdsAllowed(false)
        val archives = fixture.persistence.backupArchives(directory.resolve("backups"), hasher, "test")
        val backup = archives.create(setOf(BackupGroup.SETTINGS), BackupOrigin.MANUAL, null)
        val expected = described(live)

        // The live list changes after the backup: one rule kept and edited, one removed, one added, reordered.
        val (api, _) = saved.rules
        store.replace(
            saved.revision,
            listOf(RealTimeConversionRuleEdit(null, keep), RealTimeConversionRuleEdit(api.id, apiJpeg.copy(enabled = false))),
            4,
            true,
        )
        fixture.bean<OpdsSettingsStore>().saveOpdsAllowed(true)
        assertNotEquals(expected, described(live))

        val workspace =
            fixture.persistence.restoreWorkspace(
                directory.resolve("restore"),
                directory.resolve("downloads"),
                LocalChapterImportFiles(directory.resolve("downloads/staging/imports")),
                hasher,
            )
        workspace.begin("session", keepDownloads = false, createdAt = 1)
        checkNotNull(archives.open(backup.id)).input.use { workspace.receive(it, Long.MAX_VALUE) }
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
                groups = setOf(BackupGroup.SETTINGS.id),
                options = RestoreOptions(),
                downloads = false,
                listedSources = emptyList(),
            ),
        )

        val restored = directory.resolve("restore").resolve(RestoreSwap.INCOMING)
        assertEquals(expected, described(restored))
        assertEquals(listOf("1", "1", "3"), described(restored).second)
        // "Converter também as imagens dentro do CBZ" and "Permitir OPDS" travel with the settings.
        assertEquals(
            listOf(listOf("0")),
            SqliteBackupDatabase.rows(restored, "real_time_conversion_settings", listOf("convert_opds_archives")),
        )
        assertEquals(listOf(listOf("0")), SqliteBackupDatabase.rows(restored, "opds_settings", listOf("allowed")))
    }

    @Test
    fun `a restore without server settings keeps the current rules and limit`() {
        val fixture = fixture()
        val store = fixture.bean<RealTimeConversionStore>()
        val saved = store.replace(0, listOf(RealTimeConversionRuleEdit(null, apiJpeg)), 3)
        val groups = setOf(BackupGroup.USERS, BackupGroup.READING)
        val backup = directory.resolve("users.sqlite")
        fixture.persistence.backupSnapshots.snapshot(backup, groups)

        store.replace(saved.revision, listOf(RealTimeConversionRuleEdit(null, readerWebp), RealTimeConversionRuleEdit(null, keep)), 5)
        val current = described(live)
        val result = directory.resolve("result.sqlite")
        SqliteBackupDatabase.open(live).use { SqliteBackupDatabase.vacuumInto(it, result) }
        SqliteGroupMerge.merge(result, backup, groups, null)

        assertEquals(current, described(result))
        assertEquals(listOf("1", "2", "5"), described(result).second)
    }
}
