package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.RepositoryHeader
import app.mangahappiness.application.stores.TrackerClientStore
import app.mangahappiness.infrastructure.distribution.HttpSourceRepositoryDistribution
import app.mangahappiness.infrastructure.distribution.RepositoryHeaderRecords
import app.mangahappiness.infrastructure.distribution.SqliteRepositoryHeaderStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

/** Secrets in business SQLite: encrypted, bound to the configured key, and imported from the old file once. */
@WithPersistence
class EncryptedSecretsTest {
    @TempDir lateinit var directory: Path

    private val validate = HttpSourceRepositoryDistribution()::validateHeaders

    private fun headerStore(fixture: PersistenceFixture) = SqliteRepositoryHeaderStore(fixture.bean<RepositoryHeaderRecords>(), validate)

    @Test
    fun `the database opens only with the key that encrypted it`() {
        val path = directory.resolve("key.sqlite")
        PersistenceFixture(path).bean<TrackerClientStore>().save("myanimelist", "client-1", "secret-1", keepSecret = false)
        val other = Base64.getEncoder().encodeToString(ByteArray(32) { 9 })
        val failure = assertThrows<Exception> { PersistenceFixture(path, secretsKey = other) }
        val messages = generateSequence<Throwable>(failure) { it.cause }.mapNotNull { it.message }.joinToString(" | ")
        assertTrue(messages.contains("MANGA_SECRETS_KEY is not the key"), messages)
        assertEquals("client-1", PersistenceFixture(path).bean<TrackerClientStore>().client("myanimelist")?.clientId)
    }

    @Test
    fun `tracker clients keep the id readable, the secret optional and nothing in clear text`() {
        val fixture = PersistenceFixture(directory.resolve("clients.sqlite"))
        val clients = fixture.bean<TrackerClientStore>()
        assertNull(clients.client("myanimelist"))
        clients.save("myanimelist", "client-abc", "secret-xyz", keepSecret = false)
        clients.save("myanimelist", "client-def", null, keepSecret = true)
        val saved = clients.client("myanimelist")
        assertEquals("client-def", saved?.clientId)
        assertEquals("secret-xyz", saved?.clientSecret)
        assertFalse(saved.toString().contains("secret-xyz"))
        clients.save("myanimelist", "client-def", null, keepSecret = false)
        assertNull(clients.client("myanimelist")?.clientSecret)
        val bytes = fixture.persistedBytes()
        assertFalse(bytes.contains("client-abc") || bytes.contains("client-def") || bytes.contains("secret-xyz"))
        assertTrue(clients.delete("myanimelist"))
        assertNull(clients.client("myanimelist"))
    }

    @Test
    fun `repository headers are encrypted, validated and removed with an empty list`() {
        val fixture = PersistenceFixture(directory.resolve("headers.sqlite"))
        val store = headerStore(fixture)
        store.replace("https://example.test/index.json", listOf(RepositoryHeader("Authorization", "Bearer private-token")))
        val saved = store.headers("https://example.test/index.json").single()
        assertEquals("Authorization" to "Bearer private-token", saved.name to saved.value)
        assertFalse(fixture.persistedBytes().contains("private-token"))
        assertTrue(store.headers("https://other.test/index.json").isEmpty())
        assertThrows<Exception> { store.replace("https://example.test/index.json", listOf(RepositoryHeader("Host", "x"))) }
        store.replace("https://example.test/index.json", emptyList())
        assertTrue(store.headers("https://example.test/index.json").isEmpty())
    }
}
