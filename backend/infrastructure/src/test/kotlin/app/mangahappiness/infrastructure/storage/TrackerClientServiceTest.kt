package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.TrackerProvider
import app.mangahappiness.application.models.TrackerAccount
import app.mangahappiness.application.models.TrackerAuthKind
import app.mangahappiness.application.models.TrackerClient
import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.application.models.TrackerProgress
import app.mangahappiness.application.models.TrackerTestResult
import app.mangahappiness.application.models.TrackerWork
import app.mangahappiness.application.services.TrackerClientService
import app.mangahappiness.application.stores.TrackerClientStore
import app.mangahappiness.domain.models.tracker.TrackerRuleViolation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class TrackerClientServiceTest {
    @TempDir lateinit var directory: Path

    /** Accepts only `good-id`; records the client of each test. */
    private class Provider(
        override val id: String = "myanimelist",
        override val requiresClient: Boolean = true,
    ) : TrackerProvider {
        override val name = id
        override val authKind = TrackerAuthKind.OAUTH
        override val available = true
        val tested = mutableListOf<Pair<String, String?>>()

        override fun testClient(client: TrackerClient) {
            tested += client.clientId to client.clientSecret
            if (client.clientId != "good-id") throw TrackerFailure(TrackerFailure.INVALID_CREDENTIALS)
        }

        override fun account(credentials: TrackerCredentials) = TrackerAccount("1", "one")

        override fun search(
            credentials: TrackerCredentials,
            query: String,
        ) = emptyList<TrackerWork>()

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

    @Test
    fun `typed values are tested without being saved and fall back to the saved secret`() {
        val store = PersistenceFixture(directory.resolve("clients.sqlite")).bean<TrackerClientStore>()
        val provider = Provider()
        val service = TrackerClientService(listOf(provider), store)

        assertEquals(TrackerTestResult.VALID, service.test("myanimelist", " good-id ", "typed-secret").result)
        assertNull(store.client("myanimelist"), "testing never saves")
        assertEquals(TrackerTestResult.INVALID, service.test("myanimelist", "bad-id").result)
        assertEquals(
            TrackerRuleViolation.PROVIDER_UNAVAILABLE,
            assertThrows<TrackerRuleViolation> { service.test("myanimelist") }.code,
        )

        service.save("myanimelist", "good-id", "saved-secret", keepSecret = false)
        service.test("myanimelist", "other-id", "")
        assertEquals("other-id" to "saved-secret", provider.tested.last(), "an empty secret uses the saved one")
        assertEquals(TrackerTestResult.VALID, service.test("myanimelist").result)
        assertEquals("good-id" to "saved-secret", provider.tested.last(), "without values, the saved client")
        assertThrows<TrackerRuleViolation> { service.test("myanimelist", "with space") }
    }

    @Test
    fun `a provider without a client is listed as not needing one and cannot get one`() {
        val store = PersistenceFixture(directory.resolve("no-client.sqlite")).bean<TrackerClientStore>()
        val service = TrackerClientService(listOf(Provider(), Provider("kitsu", requiresClient = false)), store)

        assertEquals(listOf("myanimelist" to true, "kitsu" to false), service.clients().map { it.provider to it.required })
        assertEquals(
            TrackerRuleViolation.UNKNOWN_PROVIDER,
            assertThrows<TrackerRuleViolation> { service.save("kitsu", "id", "secret", keepSecret = false) }.code,
        )
        assertEquals(TrackerRuleViolation.UNKNOWN_PROVIDER, assertThrows<TrackerRuleViolation> { service.test("kitsu", "id") }.code)
        assertNull(store.client("kitsu"))
    }
}
