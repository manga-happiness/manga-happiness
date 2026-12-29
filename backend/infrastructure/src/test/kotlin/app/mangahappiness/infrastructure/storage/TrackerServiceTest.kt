package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.TrackerProvider
import app.mangahappiness.application.models.TrackerAccount
import app.mangahappiness.application.models.TrackerAuthKind
import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.application.models.TrackerProgress
import app.mangahappiness.application.models.TrackerTestResult
import app.mangahappiness.application.models.TrackerWork
import app.mangahappiness.application.services.TrackerService
import app.mangahappiness.application.stores.TrackerConnectionStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.tracker.TrackerConnectionState
import app.mangahappiness.domain.models.tracker.TrackerRuleViolation
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.storage.exposed.tables.TrackerConnectionsTable
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.nio.file.Path
import java.util.UUID

@WithPersistence
class TrackerServiceTest {
    @TempDir lateinit var directory: Path

    /** A fake OAuth provider: codes name the account they authorize, tokens carry a generation. */
    private class FakeProvider(
        override val id: String = "myanimelist",
        override val authKind: TrackerAuthKind = TrackerAuthKind.OAUTH,
    ) : TrackerProvider {
        override val name = id
        override var available = true
        var accepted = setOf("token-1")
        var refreshes = 0
        var down = false
        var refreshRefused = false
        var exchangedRedirect: String? = null
        var redirectRefused = false

        override fun authorizationUrl(
            state: String,
            verifier: String,
            redirectUri: String,
        ) = "https://tracker.invalid/authorize?state=$state&redirect_uri=$redirectUri"

        override fun checkRedirect(redirectUri: String) {
            if (redirectRefused) throw TrackerFailure(TrackerFailure.REDIRECT_REFUSED, redirectUri = redirectUri)
        }

        override fun exchange(
            code: String,
            verifier: String,
            redirectUri: String,
        ): TrackerCredentials {
            assertTrue(verifier.length in 43..128)
            exchangedRedirect = redirectUri
            if (!code.startsWith("code-")) throw TrackerFailure(TrackerFailure.INVALID_CREDENTIALS)
            return TrackerCredentials("token-1:${code.removePrefix("code-")}", "refresh-secret", null)
        }

        override fun signIn(
            username: String,
            password: String,
        ): TrackerCredentials {
            if (password != "right") throw TrackerFailure(TrackerFailure.INVALID_CREDENTIALS)
            return TrackerCredentials("token-1:$username", "refresh-secret", null)
        }

        override fun refresh(credentials: TrackerCredentials): TrackerCredentials {
            if (refreshRefused) throw TrackerFailure(TrackerFailure.AUTHENTICATION_REQUIRED)
            refreshes++
            return TrackerCredentials("token-2:${credentials.accessToken.substringAfter(':')}", "refresh-secret", null)
        }

        override fun account(credentials: TrackerCredentials): TrackerAccount {
            if (down) throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
            if (credentials.accessToken.substringBefore(':') !in accepted) throw TrackerFailure(TrackerFailure.AUTHENTICATION_REQUIRED)
            val account = credentials.accessToken.substringAfter(':')
            return TrackerAccount(account, "name-$account")
        }

        override fun search(
            credentials: TrackerCredentials,
            query: String,
        ) = listOf(TrackerWork("1", query))

        override fun progress(
            credentials: TrackerCredentials,
            remoteId: String,
        ): TrackerProgress? = null

        override fun updateProgress(
            credentials: TrackerCredentials,
            remoteId: String,
            chaptersRead: Int,
        ) = TrackerProgress(chaptersRead)
    }

    private inner class Context {
        val fixture = PersistenceFixture(directory.resolve("trackers-${UUID.randomUUID()}.sqlite"))
        val users = fixture.bean<UserStore>()
        val connections = fixture.bean<TrackerConnectionStore>()
        val provider = FakeProvider()
        var clock = 1_000L
        val service =
            TrackerService(
                listOf(provider, FakeProvider("anilist"), FakeProvider("kitsu", TrackerAuthKind.PASSWORD)),
                connections,
                MemoryTrackerAuthorizationStore(now = { clock }),
                now = { clock },
            )
        val ana = user("ana")
        val bia = user("bia")

        fun user(name: String): String {
            val user = User(UUID.randomUUID().toString(), Username.parse(name), UserRole.READER, false, 1, 1, 1)
            users.create(user, "hash")
            return user.id
        }

        /** Runs the OAuth flow for [account] from the session [session] of [userId]. */
        fun connect(
            userId: String,
            account: String,
            session: String = "s".repeat(64),
            renewing: String? = null,
            tracker: String = "myanimelist",
        ) = service.complete(userId, session, tracker, "code-$account", state(userId, session, renewing, tracker))

        fun state(
            userId: String,
            session: String = "s".repeat(64),
            renewing: String? = null,
            tracker: String = "myanimelist",
        ): String {
            val url = service.authorize(userId, session, tracker, "http://localhost:8080", renewing)
            return URI(url)
                .query
                .split('&')
                .first { it.startsWith("state=") }
                .removePrefix("state=")
        }

        fun token(connectionId: String) = connections.find(ana, connectionId)?.credentials?.accessToken
    }

    @Test
    fun `a user keeps one private connection per tracker and another user sees none`() {
        val context = Context()
        assertTrue(context.service.connections(context.ana).isEmpty())
        val first = context.connect(context.ana, "acc-1")
        val second = context.connect(context.ana, "acc-2", tracker = "anilist")
        assertEquals(listOf("name-acc-1", "name-acc-2"), context.service.connections(context.ana).map { it.accountName })
        assertTrue(first.sendOnRead)
        assertFalse(first.syncOnOpen)
        assertTrue(context.service.connections(context.bia).isEmpty())
        assertEquals(
            TrackerRuleViolation.CONNECTION_NOT_FOUND,
            assertThrows<TrackerRuleViolation> { context.service.test(context.bia, second.id) }.code,
        )
        // Credentials live encrypted in the connection row: readable through the store, never in the file.
        assertEquals("token-1:acc-1", context.token(first.id))
        assertFalse(context.fixture.persistedBytes().contains("token-1"))
        assertFalse(context.fixture.persistedBytes().contains("refresh-secret"))
        assertFalse(first.toString().contains("token"))
    }

    @Test
    fun `a refused return address stops the authorization and names the address to register`() {
        val context = Context()
        context.provider.redirectRefused = true
        val refused =
            assertThrows<TrackerFailure> {
                context.service.authorize(context.ana, "s".repeat(64), "myanimelist", "https://manga.example.org/base")
            }
        assertEquals(TrackerFailure.REDIRECT_REFUSED, refused.code)
        assertEquals("https://manga.example.org/base/trackers/callback/myanimelist", refused.redirectUri)
    }

    @Test
    fun `a state is single use, bound to its session and expires`() {
        val context = Context()
        val state = context.state(context.ana)
        assertEquals(
            TrackerRuleViolation.AUTHORIZATION_EXPIRED,
            assertThrows<TrackerRuleViolation> {
                context.service.complete(context.ana, "o".repeat(64), "myanimelist", "code-acc", state)
            }.code,
        )
        // The failed attempt consumed it.
        assertThrows<TrackerRuleViolation> { context.service.complete(context.ana, "s".repeat(64), "myanimelist", "code-acc", state) }
        val late = context.state(context.ana)
        context.clock += 11 * 60_000
        assertThrows<TrackerRuleViolation> { context.service.complete(context.ana, "s".repeat(64), "myanimelist", "code-acc", late) }
        val stolen = context.state(context.ana)
        assertThrows<TrackerRuleViolation> { context.service.complete(context.bia, "s".repeat(64), "myanimelist", "code-acc", stolen) }
        assertTrue(context.service.connections(context.ana).isEmpty())
        // A refused code creates nothing.
        val refused = context.state(context.ana)
        assertThrows<TrackerFailure> { context.service.complete(context.ana, "s".repeat(64), "myanimelist", "bad", refused) }
        assertTrue(context.service.connections(context.ana).isEmpty())
    }

    @Test
    fun `the redirect follows the application origin and unconfigured providers cannot start`() {
        val context = Context()
        val url = context.service.authorize(context.ana, "s".repeat(64), "myanimelist", "http://127.0.0.1:8080")
        assertTrue(url.contains("redirect_uri=http://127.0.0.1:8080/trackers/callback/myanimelist"))
        for (base in listOf("http://x/path/", "http://x/a/../b", "http://x/a%2Fb", "http://x?q=1")) {
            assertThrows<TrackerRuleViolation> { context.service.authorize(context.ana, "s".repeat(64), "myanimelist", base) }
        }
        assertEquals(
            TrackerRuleViolation.UNKNOWN_PROVIDER,
            assertThrows<TrackerRuleViolation> { context.service.authorize(context.ana, "s".repeat(64), "other", "http://x") }.code,
        )
        context.provider.available = false
        assertEquals(
            TrackerRuleViolation.PROVIDER_UNAVAILABLE,
            assertThrows<TrackerRuleViolation> { context.service.authorize(context.ana, "s".repeat(64), "myanimelist", "http://x") }.code,
        )
    }

    @Test
    fun `the redirect keeps the deployment prefix through the token exchange`() {
        val context = Context()
        val url = context.service.authorize(context.ana, "s".repeat(64), "myanimelist", "https://Host/exemplo")
        val expected = "https://host/exemplo/trackers/callback/myanimelist"
        assertTrue(url.contains("redirect_uri=$expected"))
        val state =
            URI(url)
                .query
                .split('&')
                .first { it.startsWith("state=") }
                .removePrefix("state=")
        context.service.complete(context.ana, "s".repeat(64), "myanimelist", "code-acc-1", state)
        assertEquals(expected, context.provider.exchangedRedirect)
    }

    @Test
    fun `testing distinguishes valid, expired and unavailable and renews the credential once`() {
        val context = Context()
        val connection = context.connect(context.ana, "acc-1")
        assertEquals(TrackerTestResult(TrackerTestResult.VALID, "name-acc-1"), context.service.test(context.ana, connection.id))

        // The token expired: one refresh, then the account answers again.
        context.provider.accepted = setOf("token-2")
        assertEquals(TrackerTestResult.VALID, context.service.test(context.ana, connection.id).result)
        assertEquals(1, context.provider.refreshes)
        assertEquals(TrackerTestResult.VALID, context.service.test(context.ana, connection.id).result)
        assertEquals(1, context.provider.refreshes, "the renewed credential was stored")
        assertEquals("token-2:acc-1", context.token(connection.id))

        context.provider.down = true
        assertEquals(TrackerTestResult.UNAVAILABLE, context.service.test(context.ana, connection.id).result)
        assertEquals(
            TrackerConnectionState.CONNECTED,
            context.service
                .connections(context.ana)
                .single()
                .state,
        )

        context.provider.down = false
        context.provider.accepted = emptySet()
        context.provider.refreshRefused = true
        assertEquals(TrackerTestResult.INVALID, context.service.test(context.ana, connection.id).result)
        assertEquals(
            TrackerConnectionState.EXPIRED,
            context.service
                .connections(context.ana)
                .single()
                .state,
        )
    }

    @Test
    fun `authenticating the same account again renews the connection, another account replaces it`() {
        val context = Context()
        val original = context.connect(context.ana, "acc-1")
        context.provider.refreshRefused = true
        context.provider.accepted = emptySet()
        context.service.test(context.ana, original.id)
        context.provider.accepted = setOf("token-1")

        val renewed = context.connect(context.ana, "acc-1", renewing = original.id)
        assertEquals(original.id, renewed.id)
        assertEquals(TrackerConnectionState.CONNECTED, renewed.state)
        assertEquals("token-1:acc-1", context.token(original.id))
        // Without asking to renew, the same account is found again instead of duplicated.
        assertEquals(original.id, context.connect(context.ana, "acc-1").id)
        // Connecting the tracker again with another account replaces the connection: one per tracker.
        val other = context.connect(context.ana, "acc-2")
        assertNotEquals(original.id, other.id)
        assertEquals(listOf(other.id), context.service.connections(context.ana).map { it.id })

        val replaced = context.connect(context.ana, "acc-9", renewing = other.id)
        assertNotEquals(other.id, replaced.id)
        assertEquals(listOf(replaced.id), context.service.connections(context.ana).map { it.id })
    }

    @Test
    fun `a password provider signs in once, renews the same account and refuses a wrong password`() {
        val context = Context()
        val connection = context.service.signIn(context.ana, "kitsu", "  acc-k ", "right")
        assertEquals("name-acc-k", connection.accountName)
        assertEquals("token-1:acc-k", context.token(connection.id), "the password is never kept, only the token")
        assertFalse(context.fixture.persistedBytes().contains("right"))
        assertEquals(connection.id, context.service.signIn(context.ana, "kitsu", "acc-k", "right", connection.id).id)
        assertEquals(connection.id, context.service.signIn(context.ana, "kitsu", "acc-k", "right").id, "one connection per tracker")

        assertEquals(
            TrackerFailure.INVALID_CREDENTIALS,
            assertThrows<TrackerFailure> { context.service.signIn(context.ana, "kitsu", "acc-k", "wrong") }.code,
        )
        assertEquals(
            TrackerFailure.INVALID_CREDENTIALS,
            assertThrows<TrackerFailure> { context.service.signIn(context.ana, "kitsu", " ", "right") }.code,
        )
        assertEquals(
            TrackerRuleViolation.UNKNOWN_PROVIDER,
            assertThrows<TrackerRuleViolation> { context.service.signIn(context.ana, "myanimelist", "acc", "right") }.code,
            "an OAuth tracker never takes a password",
        )
        assertEquals(
            TrackerRuleViolation.UNKNOWN_PROVIDER,
            assertThrows<TrackerRuleViolation> {
                context.service.authorize(
                    context.ana,
                    "s".repeat(64),
                    "kitsu",
                    "http://localhost:8080",
                )
            }.code,
        )
        assertEquals(
            TrackerRuleViolation.CONNECTION_NOT_FOUND,
            assertThrows<TrackerRuleViolation> { context.service.signIn(context.bia, "kitsu", "acc-k", "right", connection.id) }.code,
        )
        assertEquals(1, context.service.connections(context.ana).size)
    }

    @Test
    fun `triggers, search, disconnection and removed users`() {
        val context = Context()
        val connection = context.connect(context.ana, "acc-1")
        val changed = context.service.updateTriggers(context.ana, connection.id, sendOnRead = false, syncOnOpen = true)
        assertFalse(changed.sendOnRead)
        assertTrue(changed.syncOnOpen)
        assertEquals(
            "Frieren",
            context.service
                .search(context.ana, connection.id, "  Frieren ")
                .single()
                .title,
        )
        assertThrows<TrackerRuleViolation> { context.service.search(context.ana, connection.id, "  ") }

        context.service.disconnect(context.ana, connection.id)
        assertTrue(context.service.connections(context.ana).isEmpty())
        assertNull(context.connections.find(context.ana, connection.id))
        assertThrows<TrackerRuleViolation> { context.service.disconnect(context.ana, connection.id) }

        // Removing a user removes their connections and credentials with them.
        context.connect(context.bia, "acc-2")
        context.users.remove(context.bia) { _, _ -> }
        assertEquals(
            0,
            context.fixture.persistence.db
                .read { TrackerConnectionsTable.selectAll().count() },
        )
    }
}
