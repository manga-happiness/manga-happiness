package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.models.UserUpdate
import app.mangahappiness.application.stores.UserSessionStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@WithPersistence
class UserPersistenceAdapterTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `concurrent first-user creations have exactly one winner`() {
        val path = directory.resolve("setup.sqlite")
        val first = PersistenceFixture(path).bean<UserStore>()
        val second = PersistenceFixture(path).bean<UserStore>()
        assertFalse(first.hasUsers())
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val results =
                listOf(first to "ana", second to "bia").map { (store, name) ->
                    pool.submit<Boolean> {
                        start.await()
                        store.createFirst(user(name, UserRole.ADMIN), "hash")
                    }
                }
            start.countDown()
            assertEquals(listOf(false, true), results.map { it.get(30, TimeUnit.SECONDS) }.sorted())
        } finally {
            pool.shutdownNow()
        }
        assertEquals(1, first.users().size)
        assertTrue(second.hasUsers())
        assertFalse(first.createFirst(user("caio", UserRole.ADMIN), "hash"))
    }

    @Test
    fun `usernames are unique without case and keep their casing`() {
        val users = PersistenceFixture(directory.resolve("unique.sqlite")).bean<UserStore>()
        users.create(user("Ana", UserRole.READER), "hash")
        assertEquals(AccountFailure.USERNAME_TAKEN, assertThrows<AccountFailure> { users.create(user("ana", UserRole.ADMIN), "x") }.code)
        assertEquals(
            "Ana",
            users
                .credentials(Username.parse("ANA"))
                ?.user
                ?.username
                ?.value,
        )
        assertEquals("hash", users.credentials(Username.parse("ana"))?.passwordHash)
        assertEquals(1, users.users().size)
    }

    @Test
    fun `updates revoke sessions on request and failed rules change nothing`() {
        val fixture = PersistenceFixture(directory.resolve("sessions.sqlite"))
        val users = fixture.bean<UserStore>()
        val sessions = fixture.bean<UserSessionStore>()
        val ana = user("ana", UserRole.CURATOR).also { users.create(it, "old") }
        sessions.open("a".repeat(64), "a".repeat(32), ana.id, 1, 100, 1_000, null, null)
        sessions.open("b".repeat(64), "b".repeat(32), ana.id, 1, 100, 1_000, null, null)
        assertEquals(UserRole.CURATOR, sessions.session("a".repeat(64))?.user?.role)

        users.update(ana.id) { target, _ -> UserUpdate(target.copy(role = UserRole.READER)) }
        assertEquals(UserRole.READER, sessions.session("a".repeat(64))?.user?.role)

        assertThrows<IllegalStateException> {
            users.update(ana.id) { target, _ ->
                check(false)
                UserUpdate(target.copy(role = UserRole.ADMIN))
            }
        }
        assertEquals(UserRole.READER, users.user(ana.id)?.role)

        users.update(ana.id) { target, _ -> UserUpdate(target, passwordHash = "new", revokeSessions = true, keepSession = "a".repeat(64)) }
        assertEquals("new", users.passwordHash(ana.id))
        assertNotNull(sessions.session("a".repeat(64)))
        assertNull(sessions.session("b".repeat(64)))

        sessions.touch("a".repeat(64), 50, 500, "203.0.113.7")
        assertEquals(500, sessions.session("a".repeat(64))?.expiresAt)
        assertEquals("203.0.113.7", sessions.session("a".repeat(64))?.clientAddress)
        sessions.purgeExpired(500)
        assertNull(sessions.session("a".repeat(64)))
        assertEquals(
            AccountFailure.USER_NOT_FOUND,
            assertThrows<AccountFailure> {
                users.update(UUID.randomUUID().toString()) { t, _ -> UserUpdate(t) }
            }.code,
        )
    }

    @Test
    fun `removing a user removes its sessions and keeps the others`() {
        val fixture = PersistenceFixture(directory.resolve("remove.sqlite"))
        val users = fixture.bean<UserStore>()
        val sessions = fixture.bean<UserSessionStore>()
        val ana = user("ana", UserRole.ADMIN).also { users.create(it, "hash") }
        val bia = user("bia", UserRole.READER).also { users.create(it, "hash") }
        sessions.open("a".repeat(64), "a".repeat(32), ana.id, 1, 100, 1_000, null, null)
        sessions.open("b".repeat(64), "b".repeat(32), bia.id, 1, 100, 1_000, null, null)
        assertThrows<IllegalStateException> { users.remove(bia.id) { _, _ -> error("rejected") } }
        assertNotNull(users.user(bia.id))
        users.remove(bia.id) { _, all -> assertEquals(2, all.size) }
        assertNull(users.user(bia.id))
        assertNull(sessions.session("b".repeat(64)))
        assertNotNull(sessions.session("a".repeat(64)))
        sessions.close("a".repeat(64))
        assertNull(sessions.session("a".repeat(64)))
    }

    private fun user(
        name: String,
        role: UserRole,
    ) = User(UUID.randomUUID().toString(), Username.parse(name), role, false, 1, 1, 1)
}
