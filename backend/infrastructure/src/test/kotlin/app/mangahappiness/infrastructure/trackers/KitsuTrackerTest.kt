package app.mangahappiness.infrastructure.trackers

import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.domain.models.tracker.TrackerEntry
import app.mangahappiness.domain.models.tracker.TrackerListStatus
import app.mangahappiness.infrastructure.json.JsonValues
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

/** The Kitsu adapter against a local fixture server speaking the documented OAuth and JSON:API contract. */
class KitsuTrackerTest {
    private class Seen(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val authorization: String?,
        val contentType: String?,
        val text: String,
    ) {
        val form: Map<String, String>
            get() =
                text
                    .split('&')
                    .filter { it.contains('=') }
                    .associate { pair ->
                        val (key, value) = pair.split('=', limit = 2)
                        URLDecoder.decode(key, StandardCharsets.UTF_8) to URLDecoder.decode(value, StandardCharsets.UTF_8)
                    }
    }

    private val seen = CopyOnWriteArrayList<Seen>()
    private val routes = mutableMapOf<String, (Seen) -> Pair<Int, String>>()
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange -> answer(exchange) }
            start()
        }
    private val base = "http://127.0.0.1:${server.address.port}"
    private var clock = 1_000_000L
    private val tracker =
        KitsuTracker("$base/api/edge", "$base/api/oauth/token", "https://kitsu.app", trackerHttpClient()) { clock }
    private val token = TrackerCredentials("access-1", "refresh-1", clock + 2_592_000_000)

    @AfterEach
    fun stop() = server.stop(0)

    private fun answer(exchange: HttpExchange) {
        val query =
            exchange.requestURI.rawQuery
                ?.split('&')
                ?.filter { it.contains('=') }
                ?.associate { pair ->
                    val (key, value) = pair.split('=', limit = 2)
                    URLDecoder.decode(key, StandardCharsets.UTF_8) to URLDecoder.decode(value, StandardCharsets.UTF_8)
                }.orEmpty()
        val request =
            Seen(
                exchange.requestMethod,
                exchange.requestURI.path,
                query,
                exchange.requestHeaders.getFirst("Authorization"),
                exchange.requestHeaders.getFirst("Content-Type"),
                exchange.requestBody.readAllBytes().toString(StandardCharsets.UTF_8),
            )
        seen += request
        val (status, text) = routes["${request.method} ${request.path}"]?.invoke(request) ?: (404 to """{"errors":[{"status":"404"}]}""")
        val bytes = text.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/vnd.api+json")
        if (status == 429) exchange.responseHeaders.add("Retry-After", "11")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun self() {
        routes["GET /api/edge/users"] = { 200 to """{"data":[{"id":"4242","type":"users","attributes":{"name":"reader"}}]}""" }
    }

    private fun body(request: Seen): JsonElement? = JsonValues.parse(request.text).at("data")

    @Test
    fun `the password is exchanged once without any client and the refresh token renews it`() {
        routes["POST /api/oauth/token"] = { request ->
            when (request.form["grant_type"]) {
                "password" -> 200 to """{"access_token":"a-2","token_type":"Bearer","expires_in":2592000,"refresh_token":"r-2"}"""
                else -> 200 to """{"access_token":"a-3","token_type":"Bearer","expires_in":2592000,"refresh_token":"r-3"}"""
            }
        }
        val issued = tracker.signIn("reader@example.invalid", "hunter2")
        assertEquals("a-2", issued.accessToken)
        assertEquals("r-2", issued.refreshToken)
        assertEquals(clock + 2_592_000_000, issued.expiresAt)
        val form = seen.single().form
        assertEquals("password", form["grant_type"])
        assertEquals("reader@example.invalid", form["username"])
        assertEquals("hunter2", form["password"])
        assertFalse(form.containsKey("client_id"), "Kitsu lets the client be omitted, so nothing is configured")
        assertFalse(form.containsKey("client_secret"))
        assertFalse(issued.toString().contains("hunter2"))

        val renewed = tracker.refresh(issued)
        assertEquals("a-3", renewed.accessToken)
        assertEquals("r-2", seen.last().form["refresh_token"])
        assertFalse(seen.last().form.containsKey("client_id"))
        assertTrue(tracker.available)
        assertFalse(tracker.requiresClient)
    }

    @Test
    fun `wrong passwords, refused refreshes and expired tokens are typed`() {
        routes["POST /api/oauth/token"] = { 400 to """{"error":"invalid_grant","error_description":"Invalid credentials"}""" }
        routes["GET /api/edge/users"] = { 401 to """{"errors":[{"title":"Invalid token","status":"401"}]}""" }
        assertEquals(TrackerFailure.INVALID_CREDENTIALS, assertThrows<TrackerFailure> { tracker.signIn("a@b.invalid", "wrong") }.code)
        assertEquals(TrackerFailure.AUTHENTICATION_REQUIRED, assertThrows<TrackerFailure> { tracker.refresh(token) }.code)
        assertEquals(TrackerFailure.AUTHENTICATION_REQUIRED, assertThrows<TrackerFailure> { tracker.account(token) }.code)
    }

    @Test
    fun `account, search and an unavailable or rate limited service`() {
        self()
        routes["GET /api/edge/manga"] = {
            200 to
                """{"data":[
                {"id":"13","type":"manga","attributes":{"slug":"one-piece","canonicalTitle":"One Piece",
                 "titles":{"en":"One Piece","en_jp":"One Piece","ja_jp":"ワンピース"},"abbreviatedTitles":["OP"],
                 "subtype":"manga","startDate":"1997-07-22","chapterCount":null,"volumeCount":108,
                 "posterImage":{"small":"https://media.invalid/13.jpg"}}},
                {"id":"99","type":"manga","attributes":{"canonicalTitle":"A novel","subtype":"novel"}}]}"""
        }
        val account = tracker.account(token)
        assertEquals("4242", account.id)
        assertEquals("reader", account.name)
        assertEquals("Bearer access-1", seen.last().authorization)
        assertEquals("true", seen.last().query["filter[self]"])

        val results = tracker.search(token, "one piece")
        assertEquals(listOf("13"), results.map { it.remoteId }, "novels are left out")
        assertEquals("One Piece", results.single().title)
        assertEquals(listOf("ワンピース", "OP"), results.single().alternativeTitles)
        assertEquals(1997, results.single().year)
        assertEquals(108, results.single().volumes)
        assertEquals("https://kitsu.app/manga/one-piece", results.single().url)
        assertEquals("one piece", seen.last().query["filter[text]"])

        routes["GET /api/edge/manga"] = { 429 to "{}" }
        val limited = assertThrows<TrackerFailure> { tracker.search(token, "x") }
        assertEquals(TrackerFailure.RATE_LIMITED, limited.code)
        assertEquals(11L, limited.retryAfterSeconds)
        routes["GET /api/edge/manga"] = { 503 to "{}" }
        assertEquals(TrackerFailure.UNAVAILABLE, assertThrows<TrackerFailure> { tracker.search(token, "x") }.code)
        assertEquals(TrackerFailure.REJECTED, assertThrows<TrackerFailure> { tracker.progress(token, "../1") }.code)
    }

    @Test
    fun `progress creates the library entry, then raises it and completes it`() {
        self()
        var entry: String? = null
        routes["GET /api/edge/library-entries"] = {
            200 to """{"data":[${entry ?: ""}],"included":[{"id":"13","type":"manga","attributes":{"chapterCount":20}}]}"""
        }
        routes["GET /api/edge/manga/13"] = { 200 to """{"data":{"id":"13","type":"manga","attributes":{"chapterCount":20}}}""" }
        val write: (Seen) -> Pair<Int, String> = { request ->
            val attributes = body(request).at("attributes")
            val status = attributes.at("status").text("current")
            entry =
                """{"id":"777","type":"libraryEntries","attributes":{"status":"$status","progress":${attributes.at(
                    "progress",
                ).int(0)}}}"""
            200 to """{"data":$entry}"""
        }
        routes["POST /api/edge/library-entries"] = write
        routes["PATCH /api/edge/library-entries/777"] = write

        assertNull(tracker.progress(token, "13"), "not in the library")
        assertEquals("4242", seen.last().query["filter[user_id]"])
        assertEquals("13", seen.last().query["filter[manga_id]"])

        val first = tracker.updateProgress(token, "13", 4)
        assertEquals(4, first.chaptersRead)
        val created = seen.last()
        assertEquals("POST", created.method)
        assertEquals("application/vnd.api+json", created.contentType)
        assertEquals("current", body(created).at("attributes").at("status").text(""))
        assertEquals(
            "4242",
            body(created)
                .at("relationships")
                .at("user")
                .at("data")
                .at("id")
                .text(""),
        )
        assertEquals(
            "13",
            body(created)
                .at("relationships")
                .at("media")
                .at("data")
                .at("id")
                .text(""),
        )
        assertEquals(
            "manga",
            body(created)
                .at("relationships")
                .at("media")
                .at("data")
                .at("type")
                .text(""),
        )

        tracker.updateProgress(token, "13", 9)
        assertEquals("PATCH", seen.last().method)
        assertEquals("777", body(seen.last()).at("id").text(""))
        assertTrue(body(seen.last()).at("attributes").at("status") == null, "an entry being read keeps its status")
        val done = tracker.updateProgress(token, "13", 25)
        assertEquals(20, done.chaptersRead, "never beyond the known total")
        assertEquals("completed", done.status)
        assertEquals(1, seen.count { it.path == "/api/edge/users" }, "the account id is looked up once per token")
    }

    @Test
    fun `the list entry is read and saved with every editable field`() {
        self()
        routes["GET /api/edge/library-entries"] = {
            200 to
                """{"data":[{"id":"777","type":"libraryEntries","attributes":{"status":"on_hold","progress":7,"ratingTwenty":15,
                "reconsuming":false,"startedAt":"2025-01-02T03:04:05.000Z","finishedAt":"2024-06-01T00:00:00.000Z"}}],
                "included":[{"id":"13","type":"manga","attributes":{"chapterCount":20}}]}"""
        }
        routes["PATCH /api/edge/library-entries/777"] = { request ->
            val attributes = body(request).at("attributes")
            200 to
                """{"data":{"id":"777","type":"libraryEntries","attributes":{"status":"${attributes.at("status").text("")}",
                "progress":${attributes.at("progress").int(0)},"ratingTwenty":${attributes.at("ratingTwenty")},
                "reconsuming":${attributes.at("reconsuming").bool(false)},"startedAt":"2026-03-01T00:00:00.000Z","finishedAt":null}}}"""
        }
        val read = tracker.entry(token, "13")!!
        assertEquals(TrackerListStatus.ON_HOLD, read.status)
        assertEquals(7, read.chaptersRead)
        assertEquals(7, read.score, "ratingTwenty 15 is 7 on the 1 to 10 scale")
        assertEquals(LocalDate.of(2025, 1, 2), read.startDate)
        assertNull(read.finishDate, "a finish before the start is shown as unset")
        assertEquals(20, read.totalChapters)

        val saved =
            tracker.saveEntry(
                token,
                "13",
                TrackerEntry(TrackerListStatus.REREADING, 12, score = 8, startDate = LocalDate.of(2026, 3, 1), totalChapters = 20),
            )
        val attributes = body(seen.last()).at("attributes")
        assertEquals("current", attributes.at("status").text(""))
        assertTrue(attributes.at("reconsuming").bool(false))
        assertEquals(12, attributes.at("progress").int(0))
        assertEquals(16, attributes.at("ratingTwenty").int(0))
        assertEquals("2026-03-01T00:00:00.000Z", attributes.at("startedAt").text(""))
        assertTrue(attributes.at("finishedAt") == null, "an unset date is not sent")
        assertEquals(TrackerListStatus.REREADING, saved.status)
        assertEquals(8, saved.score)

        tracker.saveEntry(token, "13", TrackerEntry(TrackerListStatus.PLANNED, 0, totalChapters = 20))
        val cleared = body(seen.last()).at("attributes")
        assertEquals("planned", cleared.at("status").text(""))
        assertTrue(cleared.at("ratingTwenty") is JsonNull, "no score clears it")
    }
}
