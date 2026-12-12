package app.mangahappiness.domain

import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.domain.models.backup.BackupRuleViolation
import app.mangahappiness.domain.models.backup.BackupSettings
import app.mangahappiness.domain.models.backup.StoredBackup
import app.mangahappiness.domain.services.BackupBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class BackupRulesTest {
    @Test
    fun `users are optional, account groups need them and personal libraries need the server library`() {
        assertThrows<BackupRuleViolation> { BackupBusinessService.selection(emptySet()) }
        assertEquals(setOf(BackupGroup.SERVER_LIBRARY), BackupBusinessService.selection(setOf(BackupGroup.SERVER_LIBRARY)))
        for (group in listOf(BackupGroup.READING, BackupGroup.TRACKERS, BackupGroup.WEBHOOKS, BackupGroup.READING_API_KEYS)) {
            assertThrows<BackupRuleViolation> { BackupBusinessService.selection(setOf(group)) }
            assertEquals(setOf(group, BackupGroup.USERS), BackupBusinessService.selection(setOf(group, BackupGroup.USERS)))
        }
        val accountGroups =
            setOf(
                BackupGroup.USERS,
                BackupGroup.PERSONAL_LIBRARIES,
                BackupGroup.PERSONAL_DEFAULT_CATEGORIES,
                BackupGroup.READING,
                BackupGroup.TRACKERS,
                BackupGroup.WEBHOOKS,
                BackupGroup.READING_API_KEYS,
            )
        assertEquals(
            BackupGroup.entries.toSet() - accountGroups,
            BackupBusinessService.withoutGroup(BackupGroup.entries.toSet(), BackupGroup.USERS),
        )
        assertEquals(
            setOf(BackupGroup.USERS, BackupGroup.SERVER_LIBRARY, BackupGroup.PERSONAL_LIBRARIES),
            BackupBusinessService.selection(setOf(BackupGroup.USERS, BackupGroup.SERVER_LIBRARY, BackupGroup.PERSONAL_LIBRARIES)),
        )
        val rejected = assertThrows<BackupRuleViolation> { BackupBusinessService.selection(setOf(BackupGroup.PERSONAL_LIBRARIES)) }
        assertEquals(BackupRuleViolation.INVALID_GROUPS, rejected.code)
        assertEquals(BackupGroup.entries.toSet(), BackupBusinessService.selection(BackupGroup.entries))
    }

    @Test
    fun `default category groups need their library and go with it`() {
        val all = BackupGroup.entries.toSet()
        for (selection in listOf(
            setOf(BackupGroup.SERVER_DEFAULT_CATEGORIES),
            setOf(BackupGroup.USERS, BackupGroup.SERVER_LIBRARY, BackupGroup.PERSONAL_DEFAULT_CATEGORIES),
        )) {
            assertEquals(
                BackupRuleViolation.INVALID_GROUPS,
                assertThrows<BackupRuleViolation> { BackupBusinessService.selection(selection) }.code,
            )
        }
        assertEquals(
            setOf(BackupGroup.SERVER_LIBRARY, BackupGroup.SERVER_DEFAULT_CATEGORIES),
            BackupBusinessService.selection(setOf(BackupGroup.SERVER_LIBRARY, BackupGroup.SERVER_DEFAULT_CATEGORIES)),
        )
        // Each default group is optional: its library stays without it.
        assertEquals(
            all - BackupGroup.SERVER_DEFAULT_CATEGORIES,
            BackupBusinessService.withoutGroup(all, BackupGroup.SERVER_DEFAULT_CATEGORIES),
        )
        assertEquals(
            all - BackupGroup.PERSONAL_DEFAULT_CATEGORIES,
            BackupBusinessService.withoutGroup(all, BackupGroup.PERSONAL_DEFAULT_CATEGORIES),
        )
        assertEquals(
            all - BackupGroup.PERSONAL_LIBRARIES - BackupGroup.PERSONAL_DEFAULT_CATEGORIES,
            BackupBusinessService.withoutGroup(all, BackupGroup.PERSONAL_LIBRARIES),
        )
    }

    @Test
    fun `removing the server library removes its dependents and keeps independent groups`() {
        val all = BackupGroup.entries.toSet()
        val remaining = BackupBusinessService.withoutGroup(all, BackupGroup.SERVER_LIBRARY)
        assertTrue(BackupGroup.PERSONAL_LIBRARIES !in remaining)
        assertTrue(BackupGroup.SERVER_DEFAULT_CATEGORIES !in remaining && BackupGroup.PERSONAL_DEFAULT_CATEGORIES !in remaining)
        assertTrue(BackupGroup.TRACKERS in remaining && BackupGroup.DOWNLOAD_RECORDS in remaining && BackupGroup.READING in remaining)
        assertThrows<BackupRuleViolation> { BackupBusinessService.groups(listOf("unknown")) }
    }

    @Test
    fun `settings bound the interval and the retention and validate the selection`() {
        assertThrows<BackupRuleViolation> { BackupBusinessService.settings(BackupSettings(intervalHours = 0)) }
        assertThrows<BackupRuleViolation> { BackupBusinessService.settings(BackupSettings(intervalHours = 721)) }
        assertThrows<BackupRuleViolation> { BackupBusinessService.settings(BackupSettings(retention = 0)) }
        assertThrows<BackupRuleViolation> {
            BackupBusinessService.settings(BackupSettings(groups = setOf(BackupGroup.PERSONAL_LIBRARIES, BackupGroup.USERS)))
        }
        assertEquals(720, BackupBusinessService.settings(BackupSettings(intervalHours = 720)).intervalHours)
    }

    @Test
    fun `missed runs collapse into one and the next follows the interval`() {
        val hour = 3_600_000L
        assertNull(BackupBusinessService.nextRunAt(BackupSettings(enabled = false), 0))
        assertEquals(5L, BackupBusinessService.nextRunAt(BackupSettings(enabled = true), 5))
        val settings = BackupSettings(enabled = true, intervalHours = 24, lastRunAt = 0)
        // Three schedules were missed: the run is due now, once.
        assertEquals(24 * hour, BackupBusinessService.nextRunAt(settings, 80 * hour))
        assertEquals(104 * hour, BackupBusinessService.nextRunAt(settings.copy(lastRunAt = 80 * hour), 80 * hour))
    }

    @Test
    fun `retention keeps the newest automatic backups and every manual one`() {
        val backups =
            (1..9).map { StoredBackup("a$it", it.toLong(), BackupOrigin.AUTOMATIC, setOf(BackupGroup.USERS), 1, false) } +
                StoredBackup("m", 0, BackupOrigin.MANUAL, setOf(BackupGroup.USERS), 1, false)
        assertEquals(listOf("a2", "a1"), BackupBusinessService.expired(backups, 7).map { it.id })
    }
}
