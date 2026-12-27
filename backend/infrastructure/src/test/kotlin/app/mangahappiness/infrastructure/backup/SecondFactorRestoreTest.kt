package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.stores.SecondFactorStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.infrastructure.backup.sqlite.BackupTablePlan
import app.mangahappiness.infrastructure.backup.sqlite.BackupTableTreatment
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** A restore keeps a second factor only with its secret, from the file or kept from this server. */
@WithPersistence
class SecondFactorRestoreTest {
    @TempDir lateinit var directory: Path

    private val ana = "00000000-0000-4000-8000-000000000001"

    private val hasher = Argon2PasswordHasher()

    private val fixture: PersistenceFixture by lazy {
        PersistenceFixture(
            directory.resolve("business.sqlite"),
            listOf(BusinessPersistence.MIGRATIONS, "classpath:db/backup-fixture"),
        ).also {
            val store = it.bean<SecondFactorStore>()
            check(store.startSetup(ana, ByteArray(20) { index -> index.toByte() }, 10))
            check(store.confirm(ana, 10, 1, 20, listOf("e".repeat(64))))
        }
    }

    private val archives by lazy { fixture.persistence.backupArchives(directory.resolve("backups"), hasher, "test") }

    private fun restore(
        name: String,
        groups: Set<BackupGroup>,
        options: RestoreOptions,
    ): Pair<Path, List<String>> {
        val backup = archives.create(groups, BackupOrigin.MANUAL, null)
        val workspace =
            fixture.persistence.restoreWorkspace(
                directory.resolve("restore-$name"),
                directory.resolve("downloads"),
                LocalChapterImportFiles(directory.resolve("downloads/staging/imports")),
                hasher,
            )
        workspace.begin("session-$name", keepDownloads = false, createdAt = 1)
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
                groups = groups.map { it.id }.toSet(),
                options = options,
                downloads = false,
                listedSources = prepared.sources.map { it.sourceId },
            ),
        )
        return directory.resolve("restore-$name").resolve(RestoreSwap.INCOMING) to prepared.pending
    }

    private fun secondFactor(database: Path): List<String?> =
        SqliteBackupDatabase
            .rows(database, "users", listOf("second_factor_secret", "second_factor_confirmed_at"))
            .first()

    private fun recoveryCodes(database: Path): Int = SqliteBackupDatabase.rows(database, "user_recovery_codes", listOf("code_hash")).size

    @Test
    fun `a backup with secrets keeps the second factor`() {
        val (restored, pending) = restore("secrets", setOf(BackupGroup.USERS, BackupGroup.SECRETS), RestoreOptions())
        val row = secondFactor(restored)
        assertTrue(checkNotNull(row[0]).startsWith("v1:"))
        assertNotNull(row[1])
        assertEquals(1, recoveryCodes(restored))
        assertFalse(pending.any { it.startsWith("second-factor:") }, pending.toString())
    }

    @Test
    fun `deleting the secrets turns the second factor off and lists the account`() {
        val (restored, pending) = restore("delete", setOf(BackupGroup.USERS), RestoreOptions())
        val row = secondFactor(restored)
        assertNull(row[0])
        assertNull(row[1])
        assertEquals(0, recoveryCodes(restored))
        assertEquals(listOf("second-factor:ana"), pending.filter { it.startsWith("second-factor:") })
    }

    @Test
    fun `keeping the current secrets keeps the second factor of a continuing account`() {
        val (restored, _) = restore("keep", setOf(BackupGroup.USERS), RestoreOptions(keepSecrets = true))
        val row = secondFactor(restored)
        assertTrue(checkNotNull(row[0]).startsWith("v1:"))
        assertNotNull(row[1])
        assertEquals(1, recoveryCodes(restored))
    }

    @Test
    fun `known devices never enter a backup and recovery codes go with the accounts`() {
        assertEquals(BackupTableTreatment.Excluded, BackupTablePlan.tables["known_devices"])
        assertEquals(BackupTableTreatment.Grouped(BackupGroup.USERS), BackupTablePlan.tables["user_recovery_codes"])
    }
}
