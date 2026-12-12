package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.LogSettings
import app.mangahappiness.application.models.OutboundProxyEdit
import app.mangahappiness.application.models.ProxyCredentialEdit
import app.mangahappiness.application.models.ProxyCredentials
import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.stores.LogSettingsStore
import app.mangahappiness.application.stores.OutboundProxyStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.domain.models.proxies.ProxyCoverage
import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** The log buffer size is a server setting: it starts at 4 MiB and travels with "Configurações do servidor". */
@WithPersistence
class LogSettingsBackupTest {
    @TempDir lateinit var directory: Path

    private val ana = "00000000-0000-4000-8000-000000000001"

    @Test
    fun `a settings restore that removes the proxy secret changes its revision`() {
        val hasher = Argon2PasswordHasher()
        val fixture =
            PersistenceFixture(directory.resolve("business.sqlite"), listOf(BusinessPersistence.MIGRATIONS, "classpath:db/backup-fixture"))
        val store = fixture.bean<OutboundProxyStore>()
        val credentials = ProxyCredentialEdit.Set(ProxyCredentials("proxy-user", "proxy-password"))
        val proxy = OutboundProxyEdit(null, "proxy", true, ProxyEndpoint("proxy.example", 3128), ProxyCoverage.All, credentials)
        assertTrue(store.replaceList(0, listOf(proxy)))
        val live = store.list().proxies.single()
        val archives = fixture.persistence.backupArchives(directory.resolve("backups"), hasher, "test")
        val backup = archives.create(setOf(BackupGroup.SETTINGS), BackupOrigin.MANUAL, null)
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
        val (key, revision, expected, credential) =
            SqliteBackupDatabase
                .rows(
                    restored,
                    "outbound_proxies",
                    listOf("stable_key", "revision", "credential_expected", "credential"),
                ).single()
        assertEquals(live.id, key)
        assertNotEquals(live.revision.toString(), revision)
        assertEquals("1", expected)
        assertNull(credential)
    }

    @Test
    fun `the saved size starts at the default and a settings restore brings it back`() {
        val hasher = Argon2PasswordHasher()
        val fixture =
            PersistenceFixture(directory.resolve("business.sqlite"), listOf(BusinessPersistence.MIGRATIONS, "classpath:db/backup-fixture"))
        val store = fixture.bean<LogSettingsStore>()
        assertEquals(LogSettings(4), store.logSettings())
        store.saveLogSettings(LogSettings(16))
        val archives = fixture.persistence.backupArchives(directory.resolve("backups"), hasher, "test")
        val backup = archives.create(setOf(BackupGroup.SETTINGS), BackupOrigin.MANUAL, null)
        store.saveLogSettings(LogSettings(2))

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
        assertEquals(listOf(listOf("1", "16")), SqliteBackupDatabase.rows(restored, "log_settings", listOf("id", "buffer_megabytes")))
        assertEquals(LogSettings(2), store.logSettings(), "the live database keeps its value until the swap")
    }
}
