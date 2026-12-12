package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.stores.BackupSettingsStore
import app.mangahappiness.application.stores.SettingsStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupSettings
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class BackupSettingsPersistenceTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `the backup password is stored encrypted and erased when removed`() {
        val fixture = PersistenceFixture(directory.resolve("business.sqlite"))
        val settings = fixture.bean<BackupSettingsStore>()
        settings.savePassword("uma senha  com espaços ")
        assertTrue(settings.passwordSet())
        assertEquals("uma senha  com espaços ", settings.password())
        assertFalse("uma senha  com espaços" in fixture.persistedBytes())
        settings.savePassword(null)
        assertFalse(settings.passwordSet())
        assertNull(settings.password())
    }

    @Test
    fun `schedule settings round-trip and keep the last run`() {
        val fixture = PersistenceFixture(directory.resolve("business.sqlite"))
        val settings = fixture.bean<BackupSettingsStore>()
        settings.markRun(42)
        val saved =
            settings.saveSettings(
                BackupSettings(
                    groups = setOf(BackupGroup.USERS, BackupGroup.SERVER_LIBRARY),
                    intervalHours = 6,
                    usePassword = true,
                    enabled = true,
                    retention = 3,
                ),
            )
        assertEquals(setOf(BackupGroup.USERS, BackupGroup.SERVER_LIBRARY), saved.groups)
        assertEquals(42L, saved.lastRunAt)
        settings.disable(BackupSettings.PASSWORD_MISSING)
        assertEquals(BackupSettings.PASSWORD_MISSING, settings.settings().disabledReason)
        assertFalse(settings.settings().enabled)
        settings.recordOutcome("BACKUP_FAILED", 7)
        assertEquals("BACKUP_FAILED", settings.lastFailure()?.code)
        settings.recordOutcome(null, 8)
        assertNull(settings.lastFailure())
    }
}
