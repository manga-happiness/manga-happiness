package app.mangahappiness.infrastructure.trackers

import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.models.TrackerClient
import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.domain.models.tracker.TrackerEntry
import app.mangahappiness.domain.models.tracker.TrackerListStatus
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

/** The MyAnimeList adapter against a local fixture server speaking the documented v2 contract. */
class MyAnimeListTrackerTest {
    private class Seen(
        val method: String,
        val path: String,
        val query: String?,
        val authorization: String?,
        val form: Map<String, String>,
    )

    private val seen = CopyOnWriteArrayList<Seen>()
    private val routes = mutableMapOf<String, (Seen) -> Pair<Int, String>>()
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange -> answer(exchange) }
            start()
        }
    private val base = "http://127.0.0.1:${server.address.port}"
    private var clock = 1_000_000L
    private var registered: TrackerClient? = TrackerClient("client-1", "secret-1")
    private val tracker =
        MyAnimeListTracker({ registered }, "$base/v1/oauth2", "$base/v2", trackerHttpClient()) { clock }
    private val token = TrackerCredentials("access-1", "refresh-1", clock + 3_600_000)

    @AfterEach
    fun stop() = server.stop(0)

    private fun answer(exchange: HttpExchange) {
        val body = exchange.requestBody.readAllBytes().toString(StandardCharsets.UTF_8)
        val form =
            body
                .split('&')
                .filter { it.contains('=') }
                .associate { pair ->
                    val (key, value) = pair.split('=', limit = 2)
                    URLDecoder.decode(key, StandardCharsets.UTF_8) to URLDecoder.decode(value, StandardCharsets.UTF_8)
                }
        val request =
            Seen(
                exchange.requestMethod,
                exchange.requestURI.path,
                exchange.requestURI.rawQuery,
                exchange.requestHeaders.getFirst("Authorization"),
                form,
            )
        seen += request
        val (status, text) = routes["${request.method} ${request.path}"]?.invoke(request) ?: (404 to """{"error":"not_found"}""")
        val bytes = text.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        if (status == 429) exchange.responseHeaders.add("Retry-After", "7")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    @Test
    fun `authorization uses plain PKCE, the state and the redirect it will come back to`() {
        val url = URI(tracker.authorizationUrl("state-1", "v".repeat(64), "http://localhost:8080/trackers/callback/myanimelist"))
        val query =
            url.rawQuery.split('&').associate {
                val (key, value) = it.split('=', limit = 2)
                key to URLDecoder.decode(value, StandardCharsets.UTF_8)
            }
        assertEquals("/v1/oauth2/authorize", url.path)
        assertEquals("code", query["response_type"])
        assertEquals("client-1", query["client_id"])
        assertEquals("v".repeat(64), query["code_challenge"])
        assertEquals("plain", query["code_challenge_method"])
        assertEquals("state-1", query["state"])
        assertEquals("http://localhost:8080/trackers/callback/myanimelist", query["redirect_uri"])
        assertTrue(tracker.available)
        assertTrue(tracker.requiresClient)
        registered = null
        assertFalse(tracker.available)
        assertEquals(
            TrackerFailure.INVALID_CREDENTIALS,
            assertThrows<TrackerFailure> { tracker.authorizationUrl("s", "v", "http://x") }.code,
        )
    }

    @Test
    fun `a refused redirect is reported before leaving and any other answer lets the browser go`() {
        val redirect = "https://manga.example.org/trackers/callback/myanimelist"
        routes["GET /v1/oauth2/authorize"] = { 401 to """{"error":"invalid_client"}""" }
        val refused = assertThrows<TrackerFailure> { tracker.checkRedirect(redirect) }
        assertEquals(TrackerFailure.REDIRECT_REFUSED, refused.code)
        assertEquals(redirect, refused.redirectUri)
        val query = URLDecoder.decode(seen.single().query, StandardCharsets.UTF_8)
        assertTrue(query.contains("client_id=client-1"))
        assertTrue(query.contains("redirect_uri=$redirect"))

        for (status in listOf(200, 302, 403, 429, 503)) {
            routes["GET /v1/oauth2/authorize"] = { status to "{}" }
            tracker.checkRedirect(redirect)
        }
        server.stop(0)
        tracker.checkRedirect(redirect)
    }

    @Test
    fun `the code and refresh tokens are exchanged with the client credentials`() {
        routes["POST /v1/oauth2/token"] = { request ->
            when (request.form["grant_type"]) {
                "authorization_code" -> 200 to """{"token_type":"Bearer","expires_in":3600,"access_token":"a-2","refresh_token":"r-2"}"""
                else -> 200 to """{"token_type":"Bearer","expires_in":2678400,"access_token":"a-3","refresh_token":"r-3"}"""
            }
        }
        val issued = tracker.exchange("code-1", "v".repeat(64), "http://localhost:8080/trackers/callback/myanimelist")
        assertEquals("a-2", issued.accessToken)
        assertEquals(clock + 3_600_000, issued.expiresAt)
        val exchange = seen.single().form
        assertEquals("client-1", exchange["client_id"])
        assertEquals("secret-1", exchange["client_secret"])
        assertEquals("code-1", exchange["code"])
        assertEquals("v".repeat(64), exchange["code_verifier"])
        assertEquals("http://localhost:8080/trackers/callback/myanimelist", exchange["redirect_uri"])

        val renewed = tracker.refresh(issued)
        assertEquals("a-3", renewed.accessToken)
        assertEquals("r-2", seen.last().form["refresh_token"])
        assertFalse(issued.toString().contains("a-2"), "credentials never print their secrets")
    }

    @Test
    fun `a refused code, an expired token and a refused refresh are typed`() {
        routes["POST /v1/oauth2/token"] = { 400 to """{"error":"invalid_grant"}""" }
        routes["GET /v2/users/@me"] = { 401 to """{"error":"invalid_token"}""" }
        assertEquals(
            TrackerFailure.INVALID_CREDENTIALS,
            assertThrows<TrackerFailure> { tracker.exchange("bad", "v".repeat(64), "http://localhost/x") }.code,
        )
        assertEquals(TrackerFailure.AUTHENTICATION_REQUIRED, assertThrows<TrackerFailure> { tracker.account(token) }.code)
        assertEquals(TrackerFailure.AUTHENTICATION_REQUIRED, assertThrows<TrackerFailure> { tracker.refresh(token) }.code)
    }

    @Test
    fun `account, search and an unavailable or rate limited service`() {
        routes["GET /v2/users/@me"] = { request ->
            assertEquals("Bearer access-1", request.authorization)
            200 to """{"id":4242,"name":"reader-one"}"""
        }
        routes["GET /v2/manga"] = { request ->
            assertTrue(request.query!!.contains("q=Frieren"))
            200 to
                """
                {"data":[
                  {"node":{"id":126287,"title":"Sousou no Frieren","alternative_titles":{"en":"Frieren","ja":"葬送のフリーレン","synonyms":[]},
                   "media_type":"manga","start_date":"2020-04-28","num_chapters":0,"num_volumes":0,"main_picture":{"medium":"https://cdn/x.jpg"}}},
                  {"node":{"id":9,"title":"Frieren Novel","media_type":"light_novel"}}
                ]}
                """.trimIndent()
        }
        val account = tracker.account(token)
        assertEquals("4242", account.id)
        assertEquals("reader-one", account.name)
        val results = tracker.search(token, "Frieren")
        assertEquals(1, results.size)
        val work = results.single()
        assertEquals("126287", work.remoteId)
        assertEquals(listOf("Frieren", "葬送のフリーレン"), work.alternativeTitles)
        assertEquals(2020, work.year)
        assertNull(work.chapters)
        assertEquals("https://myanimelist.net/manga/126287", work.url)

        routes["GET /v2/manga"] = { 503 to "{}" }
        val down = assertThrows<TrackerFailure> { tracker.search(token, "Frieren") }
        assertEquals(TrackerFailure.UNAVAILABLE, down.code)
        assertTrue(down.retryable)
        routes["GET /v2/manga"] = { 429 to "{}" }
        val limited = assertThrows<TrackerFailure> { tracker.search(token, "Frieren") }
        assertEquals(TrackerFailure.RATE_LIMITED, limited.code)
        assertEquals(7L, limited.retryAfterSeconds)
    }

    @Test
    fun `a client is tested with a public search that carries only its client id`() {
        routes["GET /v2/manga"] = { request ->
            assertNull(request.authorization)
            200 to """{"data":[]}"""
        }
        tracker.testClient(TrackerClient("client-1", null))
        routes["GET /v2/manga"] = { 400 to """{"message":"Invalid client id","error":"bad_request"}""" }
        assertEquals(TrackerFailure.INVALID_CREDENTIALS, assertThrows<TrackerFailure> { tracker.testClient(TrackerClient("bad")) }.code)
        routes["GET /v2/manga"] = { 403 to "{}" }
        assertEquals(TrackerFailure.INVALID_CREDENTIALS, assertThrows<TrackerFailure> { tracker.testClient(TrackerClient("bad")) }.code)
        routes["GET /v2/manga"] = { 502 to "{}" }
        assertEquals(TrackerFailure.UNAVAILABLE, assertThrows<TrackerFailure> { tracker.testClient(TrackerClient("x")) }.code)
    }

    @Test
    fun `progress reads the list status and an update raises the counter and the status`() {
        var listed: String? = null
        routes["GET /v2/manga/42"] = {
            200 to (listed?.let { """{"id":42,"num_chapters":20,"my_list_status":$it}""" } ?: """{"id":42,"num_chapters":20}""")
        }
        routes["PUT /v2/manga/42/my_list_status"] = { request ->
            val chapters = request.form.getValue("num_chapters_read")
            val status = request.form["status"] ?: "reading"
            val saved = """{"status":"$status","num_chapters_read":$chapters}"""
            listed = saved
            200 to saved
        }
        assertNull(tracker.progress(token, "42"))
        val started = tracker.updateProgress(token, "42", 15)
        assertEquals(15, started.chaptersRead)
        assertEquals("reading", seen.last().form["status"])
        assertEquals(15, tracker.progress(token, "42")?.chaptersRead)

        tracker.updateProgress(token, "42", 18)
        assertNull(seen.last().form["status"], "an existing status is kept")
        val done = tracker.updateProgress(token, "42", 25)
        assertEquals(20, done.chaptersRead, "the counter never goes past the known total")
        assertEquals("completed", done.status)
        assertEquals(TrackerFailure.REJECTED, assertThrows<TrackerFailure> { tracker.progress(token, "../users") }.code)
    }

    @Test
    fun `the list entry is read and saved with every editable field, as Komikku maps it`() {
        routes["GET /v2/manga/42"] = { request ->
            assertTrue(request.query!!.contains("my_list_status"))
            200 to
                """
                {"id":42,"num_chapters":200,"my_list_status":{"status":"reading","is_rereading":false,"score":0,
                 "num_chapters_read":188,"start_date":"2025-01-05","finish_date":"2021-05"}}
                """.trimIndent()
        }
        val entry = tracker.entry(token, "42")!!
        assertEquals(TrackerListStatus.READING, entry.status)
        assertEquals(188, entry.chaptersRead)
        assertNull(entry.score, "a score of 0 is no score")
        assertEquals(LocalDate.of(2025, 1, 5), entry.startDate)
        assertNull(entry.finishDate, "partial dates are left alone")
        assertEquals(200, entry.totalChapters)

        routes["PUT /v2/manga/42/my_list_status"] = { request ->
            200 to
                """{"status":"${request.form["status"]}","is_rereading":${request.form["is_rereading"]},"score":${request.form["score"]},
                   "num_chapters_read":${request.form["num_chapters_read"]},"start_date":"${request.form["start_date"]}"}"""
        }
        val saved =
            tracker.saveEntry(
                token,
                "42",
                TrackerEntry(TrackerListStatus.REREADING, 150, 8, LocalDate.of(2025, 1, 5), totalChapters = 200),
            )
        val form = seen.last().form
        assertEquals("reading", form["status"])
        assertEquals("true", form["is_rereading"])
        assertEquals("8", form["score"])
        assertEquals("150", form["num_chapters_read"], "a manual edit may lower the counter")
        assertEquals("2025-01-05", form["start_date"])
        assertNull(form["finish_date"], "unset dates are not sent")
        assertEquals(TrackerListStatus.REREADING, saved.status)
        assertEquals(150, saved.chaptersRead)
        assertEquals(8, saved.score)

        tracker.saveEntry(token, "42", TrackerEntry(TrackerListStatus.PLANNED, 0, totalChapters = 200))
        assertEquals("plan_to_read", seen.last().form["status"])
        assertEquals("0", seen.last().form["score"])

        routes["GET /v2/manga/42"] = { 200 to """{"id":42,"num_chapters":0}""" }
        assertNull(tracker.entry(token, "42"), "not in the list")
    }
}
