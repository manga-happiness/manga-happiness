package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.services.ReadingApiKeyService
import app.mangahappiness.application.services.UserManagementService
import app.mangahappiness.application.stores.ReadingApiKeyStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.apikey.ReadingApiKeyRuleViolation
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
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
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@WithPersistence
class ReadingApiKeyPersistenceTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `keys are stored as hashes, listed per owner and revoked one by one`() {
        val fixture = PersistenceFixture(directory.resolve("keys.sqlite"))
        val users = fixture.bean<UserStore>()
        val service = ReadingApiKeyService(fixture.bean<ReadingApiKeyStore>())
        val ana = user("ana", UserRole.READER).also { users.create(it, "hash") }
        val bia = user("bia", UserRole.ADMIN).also { users.create(it, "hash") }

        val phone = service.create(ana.id, "  Phone  ")
        val tablet = service.create(ana.id, "Tablet")
        val admin = service.create(bia.id, "Admin phone")
        assertEquals("Phone", phone.key.name)
        assertTrue(phone.secret.matches(Regex("mhk_[A-Za-z0-9_-]{43}")))
        assertNotEquals(phone.secret, tablet.secret)

        // Only the SHA-256 hash reaches the database file.
        val stored = fixture.persistedBytes()
        listOf(phone, tablet, admin).forEach {
            assertFalse(stored.contains(it.secret), "a secret was persisted")
            assertFalse(stored.contains(it.secret.removePrefix("mhk_")), "a secret was persisted")
            assertTrue(stored.contains(sha256(it.secret)))
        }

        assertEquals(listOf("Phone", "Tablet"), service.list(ana.id).map { it.name })
        assertEquals(listOf("Admin phone"), service.list(bia.id).map { it.name })
        assertEquals(ana.id, service.authenticate(phone.secret)?.user?.id)
        assertEquals(phone.key.id, service.authenticate(phone.secret)?.keyId)
        assertEquals(UserRole.ADMIN, service.authenticate(admin.secret)?.user?.role)

        // Another user can neither revoke nor see a key it does not own.
        assertEquals(AccountFailure.API_KEY_NOT_FOUND, assertThrows<AccountFailure> { service.revoke(bia.id, phone.key.id) }.code)
        assertNotNull(service.authenticate(phone.secret))

        // Revoking deletes the key: it leaves the list, the hash leaves the store, and it cannot be revoked twice.
        service.revoke(ana.id, phone.key.id)
        assertNull(service.authenticate(phone.secret))
        assertNull(fixture.bean<ReadingApiKeyStore>().owner(sha256(phone.secret)))
        assertEquals(AccountFailure.API_KEY_NOT_FOUND, assertThrows<AccountFailure> { service.revoke(ana.id, phone.key.id) }.code)
        assertEquals(ana.id, service.authenticate(tablet.secret)?.user?.id)
        assertEquals(listOf("Tablet"), service.list(ana.id).map { it.name })

        // Malformed and unknown secrets authenticate nobody.
        listOf(null, "", "mhk_short", tablet.secret + "x", tablet.secret.uppercase(), "mhk_" + "A".repeat(43)).forEach {
            assertNull(service.authenticate(it), "$it")
        }
        assertEquals(
            ReadingApiKeyRuleViolation.INVALID_NAME,
            assertThrows<ReadingApiKeyRuleViolation> { service.create(ana.id, " ") }.code,
        )
        assertEquals(
            ReadingApiKeyRuleViolation.INVALID_NAME,
            assertThrows<ReadingApiKeyRuleViolation> { service.create(ana.id, "x".repeat(101)) }.code,
        )
        assertEquals(
            ReadingApiKeyRuleViolation.INVALID_NAME,
            assertThrows<ReadingApiKeyRuleViolation> { service.create(ana.id, "a\nb") }.code,
        )
    }

    @Test
    fun `disabling deletes every key for good and removing the user removes its keys`() {
        val fixture = PersistenceFixture(directory.resolve("owners.sqlite"))
        val users = fixture.bean<UserStore>()
        val store = fixture.bean<ReadingApiKeyStore>()
        val service = ReadingApiKeyService(store)
        val management = UserManagementService(users, Argon2PasswordHasher())
        users.create(user("root", UserRole.ADMIN), "hash")
        val ana = user("ana", UserRole.CURATOR).also { users.create(it, "hash") }
        val bia = user("bia", UserRole.READER).also { users.create(it, "hash") }
        val first = service.create(ana.id, "One")
        val second = service.create(ana.id, "Two")
        val other = service.create(bia.id, "Other")

        management.setDisabled(ana.id, true)
        assertNull(service.authenticate(first.secret))
        assertNull(service.authenticate(second.secret))
        assertEquals(emptyList<Any>(), service.list(ana.id))
        assertNull(store.owner(sha256(first.secret)))
        assertEquals(AccountFailure.UNAUTHENTICATED, assertThrows<AccountFailure> { service.create(ana.id, "While disabled") }.code)

        // Re-enabling does not bring the old keys back: new ones must be issued.
        management.setDisabled(ana.id, false)
        assertNull(service.authenticate(first.secret))
        assertNull(service.authenticate(second.secret))
        val fresh = service.create(ana.id, "After")
        assertEquals(ana.id, service.authenticate(fresh.secret)?.user?.id)
        assertEquals(bia.id, service.authenticate(other.secret)?.user?.id)

        management.remove(ana.id)
        assertNull(service.authenticate(fresh.secret))
        assertEquals(emptyList<Any>(), store.keys(ana.id))
        assertNull(store.owner(sha256(fresh.secret)))
        assertNull(store.owner(sha256(first.secret)))
        assertEquals(AccountFailure.UNAUTHENTICATED, assertThrows<AccountFailure> { service.create(ana.id, "Gone") }.code)
        assertEquals(bia.id, service.authenticate(other.secret)?.user?.id)
    }

    @Test
    fun `a key issued while its owner is disabled never authorizes`() {
        val path = directory.resolve("race.sqlite")
        val first = PersistenceFixture(path)
        val second = PersistenceFixture(path)
        val users = first.bean<UserStore>()
        users.create(user("root", UserRole.ADMIN), "hash")
        val keys = ReadingApiKeyService(second.bean<ReadingApiKeyStore>())
        val management = UserManagementService(users, Argon2PasswordHasher())
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(8) { round ->
                val owner = user("user$round", UserRole.READER).also { users.create(it, "hash") }
                val start = CountDownLatch(1)
                val issued =
                    pool.submit<String?> {
                        start.await()
                        runCatching { keys.create(owner.id, "Device") }.getOrNull()?.secret
                    }
                val disabled =
                    pool.submit {
                        start.await()
                        management.setDisabled(owner.id, true)
                    }
                start.countDown()
                disabled.get(30, TimeUnit.SECONDS)
                val secret = issued.get(30, TimeUnit.SECONDS)
                if (secret != null) assertNull(keys.authenticate(secret), "round $round")
                assertEquals(emptyList<Any>(), keys.list(owner.id), "round $round")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun sha256(value: String) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))

    private fun user(
        name: String,
        role: UserRole,
    ) = User(UUID.randomUUID().toString(), Username.parse(name), role, false, 1, 1, 1)
}
