package app.mangahappiness.infrastructure.trackers

import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.models.TrackerClient
import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.application.models.TrackerProgress
import app.mangahappiness.domain.models.tracker.TrackerEntry
import app.mangahappiness.domain.models.tracker.TrackerListStatus
import app.mangahappiness.infrastructure.json.JsonValues
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

/** The AniList adapter against a local fixture server speaking the documented OAuth and GraphQL contract. */
class AniListTrackerTest {
    private class Seen(
        val path: String,
        val authorization: String?,
        val body: JsonElement,
    ) {
        val query: String get() = body.at("query").text("")
    }

    private val seen = CopyOnWriteArrayList<Seen>()
    private var token: (Seen) -> Pair<Int, String> = { 404 to "{}" }
    private var graphql: (Seen) -> Pair<Int, String> = { 404 to "{}" }
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange -> answer(exchange) }
            start()
        }
    private val base = "http://127.0.0.1:${server.address.port}"
    private var clock = 1_000_000L
    private var registered: TrackerClient? = TrackerClient("7", "secret-1")
    private val tracker = AniListTracker({ registered }, "$base/api/v2/oauth", "$base/graphql", trackerHttpClient()) { clock }
    private val credentials = TrackerCredentials("access-1", null, clock + 31_536_000_000)

    @AfterEach
    fun stop() = server.stop(0)

    private fun answer(exchange: HttpExchange) {
        val text = exchange.requestBody.readAllBytes().toString(StandardCharsets.UTF_8)
        val request =
            Seen(exchange.requestURI.path, exchange.requestHeaders.getFirst("Authorization"), JsonValues.parse(text.ifBlank { "{}" }))
        seen += request
        val (status, body) = if (request.path.endsWith("/token")) token(request) else graphql(request)
        val bytes = body.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        if (status == 429) exchange.responseHeaders.add("Retry-After", "9")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun media(entry: String?) = """{"data":{"Media":{"id":30013,"chapters":20,"mediaListEntry":${entry ?: "null"}}}}"""

    @Test
    fun `authorization uses the code grant, the state and the redirect it will come back to`() {
        val url = URI(tracker.authorizationUrl("state-1", "v".repeat(64), "http://localhost:8080/trackers/callback/anilist"))
        val query =
            url.rawQuery.split('&').associate {
                val (key, value) = it.split('=', limit = 2)
                key to URLDecoder.decode(value, StandardCharsets.UTF_8)
            }
        assertEquals("/api/v2/oauth/authorize", url.path)
        assertEquals("code", query["response_type"])
        assertEquals("7", query["client_id"])
        assertEquals("state-1", query["state"])
        assertEquals("http://localhost:8080/trackers/callback/anilist", query["redirect_uri"])
        assertFalse(query.containsKey("code_challenge"), "AniList takes no PKCE")
        assertTrue(tracker.available)
        assertTrue(tracker.requiresClient)
        registered = TrackerClient("7", null)
        assertFalse(tracker.available, "the code grant needs the client secret")
        registered = null
        assertEquals(
            TrackerFailure.INVALID_CREDENTIALS,
            assertThrows<TrackerFailure> { tracker.authorizationUrl("s", "v", "http://x") }.code,
        )
    }

    @Test
    fun `the code is exchanged with the client secret for a token of a year without refresh`() {
        token = { 200 to """{"token_type":"Bearer","expires_in":31536000,"access_token":"a-2","refresh_token":"r-2"}""" }
        val issued = tracker.exchange("code-1", "v".repeat(64), "http://localhost:8080/trackers/callback/anilist")
        assertEquals("a-2", issued.accessToken)
        assertNull(issued.refreshToken, "AniList has no refresh grant")
        assertEquals(clock + 31_536_000_000, issued.expiresAt)
        val body = seen.single().body
        assertEquals("authorization_code", body.at("grant_type").text(""))
        assertEquals("7", body.at("client_id").text(""))
        assertEquals("secret-1", body.at("client_secret").text(""))
        assertEquals("code-1", body.at("code").text(""))
        assertEquals("http://localhost:8080/trackers/callback/anilist", body.at("redirect_uri").text(""))
        assertEquals(TrackerFailure.AUTHENTICATION_REQUIRED, assertThrows<TrackerFailure> { tracker.refresh(issued) }.code)

        token = { 400 to """{"error":"invalid_request","message":"The authorization code has expired"}""" }
        assertEquals(TrackerFailure.INVALID_CREDENTIALS, assertThrows<TrackerFailure> { tracker.exchange("old", "v", "http://x") }.code)
    }

    @Test
    fun `a client is tested by the error a code exchange answers`() {
        token = { 400 to """{"error":"invalid_request","message":"Cannot decrypt the authorization code"}""" }
        assertDoesNotThrow { tracker.testClient(TrackerClient("7", "secret-1")) }
        assertEquals(
            "manga-happiness-client-test",
            seen
                .last()
                .body
                .at("code")
                .text(""),
        )
        token = { 401 to """{"error":"invalid_client","message":"Client authentication failed"}""" }
        assertEquals(
            TrackerFailure.INVALID_CREDENTIALS,
            assertThrows<TrackerFailure> { tracker.testClient(TrackerClient("8", "wrong")) }.code,
        )
        assertEquals(TrackerFailure.INVALID_CREDENTIALS, assertThrows<TrackerFailure> { tracker.testClient(TrackerClient("7", null)) }.code)
        token = { 503 to "{}" }
        assertEquals(TrackerFailure.UNAVAILABLE, assertThrows<TrackerFailure> { tracker.testClient(TrackerClient("7", "secret-1")) }.code)
    }

    @Test
    fun `account, search, an expired token and an unavailable or rate limited service`() {
        graphql = { request ->
            when {
                request.query.contains("Viewer") -> {
                    200 to """{"data":{"Viewer":{"id":5501,"name":"reader"}}}"""
                }

                else -> {
                    200 to
                        """{"data":{"Page":{"media":[
                    {"id":30013,"title":{"userPreferred":"One Piece","romaji":"One Piece","english":"One Piece","native":"ONE PIECE"},
                     "synonyms":["OP"],"format":"MANGA","startDate":{"year":1997},"chapters":null,"volumes":null,
                     "coverImage":{"medium":"https://img.invalid/op.jpg"},"siteUrl":"https://anilist.co/manga/30013"},
                    {"id":2,"title":{"userPreferred":"A novel"},"synonyms":[],"format":"NOVEL"}]}}}"""
                }
            }
        }
        val account = tracker.account(credentials)
        assertEquals("5501", account.id)
        assertEquals("reader", account.name)
        assertEquals("Bearer access-1", seen.last().authorization)

        val results = tracker.search(credentials, "one piece")
        assertEquals(listOf("30013"), results.map { it.remoteId }, "novels are left out")
        assertEquals("One Piece", results.single().title)
        assertEquals(listOf("ONE PIECE", "OP"), results.single().alternativeTitles)
        assertEquals(1997, results.single().year)
        assertNull(results.single().chapters)
        assertEquals("https://anilist.co/manga/30013", results.single().url)
        assertEquals(
            "one piece",
            seen
                .last()
                .body
                .at("variables")
                .at("search")
                .text(""),
        )

        graphql = { 400 to """{"errors":[{"message":"Invalid token","status":400}],"data":null}""" }
        assertEquals(TrackerFailure.AUTHENTICATION_REQUIRED, assertThrows<TrackerFailure> { tracker.account(credentials) }.code)
        graphql = { 429 to """{"errors":[{"message":"Too Many Requests.","status":429}]}""" }
        val limited = assertThrows<TrackerFailure> { tracker.search(credentials, "x") }
        assertEquals(TrackerFailure.RATE_LIMITED, limited.code)
        assertEquals(9L, limited.retryAfterSeconds)
        graphql = { 500 to "{}" }
        assertEquals(TrackerFailure.UNAVAILABLE, assertThrows<TrackerFailure> { tracker.search(credentials, "x") }.code)
        graphql = { 404 to """{"errors":[{"message":"Not Found.","status":404}],"data":{"Media":null}}""" }
        assertEquals(TrackerFailure.REJECTED, assertThrows<TrackerFailure> { tracker.progress(credentials, "30013") }.code)
        assertEquals(TrackerFailure.REJECTED, assertThrows<TrackerFailure> { tracker.progress(credentials, "../x") }.code)
    }

    @Test
    fun `progress reads the list entry and an update raises the counter and the status`() {
        var entry: String? = null
        graphql = { request ->
            when {
                request.query.startsWith("mutation") -> {
                    entry = """{"status":"${if ("COMPLETED" in request.query) "COMPLETED" else "CURRENT"}","progress":${
                        Regex("progress: (\\d+)").find(request.query)!!.groupValues[1]
                    },"score":0,"startedAt":{"year":null,"month":null,"day":null},"completedAt":{"year":null,"month":null,"day":null}}"""
                    200 to """{"data":{"SaveMediaListEntry":$entry}}"""
                }

                else -> {
                    200 to media(entry)
                }
            }
        }
        assertNull(tracker.progress(credentials, "30013"), "not in the list")
        val first = tracker.updateProgress(credentials, "30013", 4)
        assertEquals(4, first.chaptersRead)
        assertTrue(seen.last().query.contains("mediaId: 30013, progress: 4, status: CURRENT"), seen.last().query)
        assertEquals(
            30013,
            seen
                .first()
                .body
                .at("variables")
                .at("id")
                .int(0),
        )

        tracker.updateProgress(credentials, "30013", 9)
        assertFalse(seen.last().query.contains("status:"), "an entry being read keeps its status")
        val done = tracker.updateProgress(credentials, "30013", 25)
        assertEquals(20, done.chaptersRead, "never beyond the known total")
        assertEquals("COMPLETED", done.status)
        assertEquals(TrackerProgress(20, "COMPLETED", 20), tracker.progress(credentials, "30013"))
    }

    @Test
    fun `the list entry is read and saved with every editable field`() {
        graphql = { request ->
            when {
                request.query.startsWith("mutation") -> {
                    200 to
                        """{"data":{"SaveMediaListEntry":{"status":"REPEATING","progress":12,"score":8,
                        "startedAt":{"year":2026,"month":3,"day":1},"completedAt":{"year":null,"month":null,"day":null}}}}"""
                }

                else -> {
                    200 to
                        media(
                            """{"status":"PAUSED","progress":7,"score":7.5,"startedAt":{"year":2025,"month":1,"day":2},
                            "completedAt":{"year":2024,"month":null,"day":null}}""",
                        )
                }
            }
        }
        val read = tracker.entry(credentials, "30013")!!
        assertEquals(TrackerListStatus.ON_HOLD, read.status)
        assertEquals(7, read.chaptersRead)
        assertEquals(7, read.score)
        assertEquals(LocalDate.of(2025, 1, 2), read.startDate)
        assertNull(read.finishDate, "a partial date is shown as unset")
        assertEquals(20, read.totalChapters)

        val saved =
            tracker.saveEntry(
                credentials,
                "30013",
                TrackerEntry(TrackerListStatus.REREADING, 12, score = 8, startDate = LocalDate.of(2026, 3, 1), totalChapters = 20),
            )
        val mutation = seen.last().query
        assertTrue(mutation.contains("status: REPEATING"), mutation)
        assertTrue(mutation.contains("progress: 12"), mutation)
        assertTrue(mutation.contains("scoreRaw: 80"), mutation)
        assertTrue(mutation.contains("startedAt: { year: 2026, month: 3, day: 1 }"), mutation)
        assertFalse(mutation.contains("completedAt:"), "an unset date is not sent, so a partial one is kept")
        assertEquals(TrackerListStatus.REREADING, saved.status)
        assertEquals(8, saved.score)

        tracker.saveEntry(credentials, "30013", TrackerEntry(TrackerListStatus.PLANNED, 0, totalChapters = 20))
        assertTrue(seen.last().query.contains("status: PLANNING"))
        assertTrue(seen.last().query.contains("scoreRaw: 0"), "no score clears it")
    }
}
