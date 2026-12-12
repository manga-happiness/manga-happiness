package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.BackupChanges
import app.mangahappiness.application.services.BackupService
import app.mangahappiness.application.stores.BackupSettingsStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.domain.models.backup.BackupRuleViolation
import app.mangahappiness.domain.models.backup.BackupSettings
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/** The automatic backup with a controlled clock: due runs, missed runs, restarts, retention and the password rule. */
@WithPersistence
class BackupSchedulerTest {
    @TempDir lateinit var directory: Path

    private val hour = 3_600_000L
    private var clock = 1_800_000_000_000L
    private val changes = AtomicInteger()

    private lateinit var fixture: PersistenceFixture

    /** A backup service as one server process composes it; a new one simulates a restart. */
    private fun service(): BackupService {
        if (!::fixture.isInitialized) fixture = PersistenceFixture(directory.resolve("business.sqlite"))
        val archives = fixture.persistence.backupArchives(directory.resolve("backups"), Argon2PasswordHasher(), "test", now = { clock })
        val notify = BackupChanges { changes.incrementAndGet() }
        return BackupService(archives, fixture.bean<BackupSettingsStore>(), notify, now = { clock })
    }

    private fun BackupService.enable(
        intervalHours: Int = 24,
        retention: Int = 7,
        usePassword: Boolean = false,
    ) = saveSettings(
        BackupSettings(
            groups = setOf(BackupGroup.USERS, BackupGroup.SETTINGS),
            intervalHours = intervalHours,
            usePassword = usePassword,
            enabled = true,
            retention = retention,
        ),
    )

    private fun BackupService.automatic() = backups().filter { it.origin == BackupOrigin.AUTOMATIC }

    @Test
    fun `a due backup runs once per interval and survives a restart without repeating`() {
        val service = service()
        service.enable()
        service.tick()
        assertEquals(1, service.automatic().size)
        assertEquals(clock + 24 * hour, service.nextRunAt())
        clock += hour
        service.tick()
        assertEquals(1, service.automatic().size)

        // A restart reads the last run from the database and does not run again early.
        val restarted = service()
        restarted.tick()
        assertEquals(1, restarted.automatic().size)
        clock += 23 * hour
        restarted.tick()
        assertEquals(2, restarted.automatic().size)
        assertTrue(changes.get() > 0)
    }

    @Test
    fun `missed schedules while the server was off run a single backup`() {
        val service = service()
        service.enable()
        service.tick()
        clock += 80 * hour
        val restarted = service()
        restarted.tick()
        restarted.tick()
        assertEquals(2, restarted.automatic().size)
        assertEquals(clock + 24 * hour, restarted.nextRunAt())
    }

    @Test
    fun `retention keeps the newest automatic backups and every manual one`() {
        val service = service()
        service.create(setOf(BackupGroup.USERS))
        service.enable(intervalHours = 1, retention = 2)
        repeat(4) {
            service.tick()
            clock += hour
        }
        val automatic = service.automatic()
        assertEquals(2, automatic.size)
        assertEquals(listOf(clock - hour, clock - 2 * hour), automatic.map { it.createdAt })
        assertEquals(1, service.backups().count { it.origin == BackupOrigin.MANUAL })
    }

    @Test
    fun `a schedule that needs a missing password turns itself off and never writes an unencrypted file`() {
        val service = service()
        assertEquals(BackupRuleViolation.PASSWORD_REQUIRED, assertThrows<BackupRuleViolation> { service.enable(usePassword = true) }.code)

        // The password disappears after the schedule was turned on (as after restoring a backup without secrets).
        service.savePassword("senha")
        service.enable(usePassword = true)
        fixture.bean<BackupSettingsStore>().savePassword(null)
        val before = changes.get()
        service.tick()
        assertEquals(0, service.backups().size)
        val settings = service.settings()
        assertFalse(settings.enabled)
        assertEquals(BackupSettings.PASSWORD_MISSING, settings.disabledReason)
        assertTrue(changes.get() > before, "the change reaches the event stream")

        // It stays off until an administrator turns it on again with a password.
        service.savePassword("senha")
        clock += 48 * hour
        service.tick()
        assertEquals(0, service.backups().size)
        service.enable(usePassword = true)
        service.tick()
        assertTrue(service.automatic().single().encrypted)
        assertEquals(null, service.settings().disabledReason)
    }

    @Test
    fun `the schedule keeps the group dependencies`() {
        val service = service()
        assertThrows<BackupRuleViolation> {
            service.saveSettings(BackupSettings(groups = setOf(BackupGroup.PERSONAL_LIBRARIES), enabled = true))
        }
        val saved =
            service.saveSettings(
                BackupSettings(groups = setOf(BackupGroup.USERS, BackupGroup.SERVER_LIBRARY, BackupGroup.PERSONAL_LIBRARIES)),
            )
        assertEquals(setOf(BackupGroup.USERS, BackupGroup.SERVER_LIBRARY, BackupGroup.PERSONAL_LIBRARIES), saved.groups)
    }

    @Test
    fun `by default the five newest automatic backups rotate`() {
        val service = service()
        assertEquals(BackupSettings.DEFAULT_RETENTION, service.settings().retention)
        service.saveSettings(BackupSettings(groups = setOf(BackupGroup.USERS), intervalHours = 1, enabled = true))
        repeat(7) {
            service.tick()
            clock += hour
        }
        assertEquals((3..7).map { clock - (8 - it) * hour }.reversed(), service.automatic().map { it.createdAt })
        assertThrows<BackupRuleViolation> { service.saveSettings(BackupSettings(retention = 0)) }
    }
}
