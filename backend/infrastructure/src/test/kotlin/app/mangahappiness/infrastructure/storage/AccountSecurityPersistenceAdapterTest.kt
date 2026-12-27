package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.UserUpdate
import app.mangahappiness.application.stores.KnownDeviceStore
import app.mangahappiness.application.stores.SecondFactorStore
import app.mangahappiness.application.stores.UserSessionStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

/** Session lists, known devices and second factors in business SQLite. */
@WithPersistence
class AccountSecurityPersistenceAdapterTest {
    @TempDir
    lateinit var directory: Path

    private companion object {
        val PA = "a".repeat(32)
        val PB = "b".repeat(32)
        val PC = "c".repeat(32)
        val PD = "d".repeat(32)
    }

    private fun user(name: String) = User(UUID.randomUUID().toString(), Username.parse(name), UserRole.READER, false, 1, 1, 1)

    @Test
    fun `sessions are listed and ended only for their owner`() {
        val fixture = PersistenceFixture(directory.resolve("sessions.sqlite"))
        val users = fixture.bean<UserStore>()
        val sessions = fixture.bean<UserSessionStore>()
        val ana = user("ana").also { users.create(it, "hash") }
        val bia = user("bia").also { users.create(it, "hash") }
        sessions.open("a".repeat(64), PA, ana.id, 1, 100, 1_000, "Firefox", "198.51.100.1")
        sessions.open("b".repeat(64), PB, ana.id, 2, 100, 1_000, "Chrome", "198.51.100.2")
        sessions.open("c".repeat(64), PC, bia.id, 3, 100, 1_000, null, null)
        assertEquals(listOf(PB, PA), sessions.sessions(ana.id).map { it.publicId })
        assertEquals("Firefox", sessions.sessions(ana.id).last().userAgent)
        assertFalse(sessions.closeOwned(ana.id, PC))
        assertNotNull(sessions.session("c".repeat(64)))
        assertTrue(sessions.closeOwned(ana.id, PB))
        assertNull(sessions.session("b".repeat(64)))
        sessions.open("d".repeat(64), PD, ana.id, 4, 100, 1_000, null, null)
        sessions.closeOthers(ana.id, "a".repeat(64))
        assertEquals(listOf(PA), sessions.sessions(ana.id).map { it.publicId })
        sessions.purgeExpired(1_000)
        assertNull(sessions.session("a".repeat(64)))
    }

    @Test
    fun `known devices are kept per account, bounded and forgotten with the password`() {
        val fixture = PersistenceFixture(directory.resolve("devices.sqlite"))
        val users = fixture.bean<UserStore>()
        val devices = fixture.bean<KnownDeviceStore>()
        val ana = user("ana").also { users.create(it, "hash") }
        val bia = user("bia").also { users.create(it, "hash") }
        devices.remember("1".repeat(64), ana.id, 10, 2)
        devices.remember("1".repeat(64), bia.id, 10, 2)
        assertTrue(devices.known("1".repeat(64), ana.id, 10))
        assertFalse(devices.known("1".repeat(64), ana.id, 11))
        devices.remember("2".repeat(64), ana.id, 20, 2)
        devices.remember("3".repeat(64), ana.id, 30, 2)
        assertFalse(devices.known("1".repeat(64), ana.id, 0))
        assertTrue(devices.known("1".repeat(64), bia.id, 0))
        users.update(ana.id) { target, _ -> UserUpdate(target, passwordHash = "new", forgetDevices = true) }
        assertFalse(devices.known("3".repeat(64), ana.id, 0))
        assertTrue(devices.known("1".repeat(64), bia.id, 0))
    }

    @Test
    fun `a second factor is sealed, accepts each step once and keeps one-use recovery codes`() {
        val fixture = PersistenceFixture(directory.resolve("second.sqlite"))
        val users = fixture.bean<UserStore>()
        val store = fixture.bean<SecondFactorStore>()
        val sessions = fixture.bean<UserSessionStore>()
        val devices = fixture.bean<KnownDeviceStore>()
        val ana = user("ana").also { users.create(it, "hash") }
        val secret = ByteArray(20) { it.toByte() }
        assertTrue(store.startSetup(ana.id, secret, 100))
        assertFalse(checkNotNull(store.secondFactor(ana.id)).active)
        assertTrue(checkNotNull(store.secondFactor(ana.id)).secret.contentEquals(secret))
        assertFalse(store.confirm(ana.id, 99, 5, 200, emptyList()))
        assertTrue(store.confirm(ana.id, 100, 5, 200, listOf("e".repeat(64), "f".repeat(64))))
        assertEquals(setOf(ana.id), store.activeUsers())
        assertFalse(store.startSetup(ana.id, secret, 300))
        assertFalse(store.acceptStep(ana.id, 5))
        assertTrue(store.acceptStep(ana.id, 6))
        assertFalse(store.acceptStep(ana.id, 6))
        assertEquals(2, store.unusedRecoveryCodes(ana.id))
        assertTrue(store.useRecoveryCode(ana.id, "e".repeat(64), 400))
        assertFalse(store.useRecoveryCode(ana.id, "e".repeat(64), 401))
        assertEquals(1, store.unusedRecoveryCodes(ana.id))
        sessions.open("a".repeat(64), PA, ana.id, 1, 10_000, 10_000, null, null)
        devices.remember("1".repeat(64), ana.id, 10, 20)
        store.remove(ana.id, revokeAccess = true)
        assertNull(store.secondFactor(ana.id))
        assertEquals(0, store.unusedRecoveryCodes(ana.id))
        assertNull(sessions.session("a".repeat(64)))
        assertFalse(devices.known("1".repeat(64), ana.id, 0))
    }
}
