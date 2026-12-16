package app.mangahappiness.server.http

import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.server.security.RouteAccess
import app.mangahappiness.server.security.RouteAuthentication
import app.mangahappiness.server.security.RoutePolicy
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.RunnerFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.HexFormat

/**
 * Records how every declared route answers, without credentials, as a reader and as an
 * administrator, on a seeded library, and compares it with the committed reference. The reference
 * fixes status codes, relevant headers and the JSON shape of bodies (field names, explicit nulls,
 * date formats and error codes) independently of the web framework that serves them.
 *
 * Run with `-Dmanga.characterization.record=true` to rewrite the reference after a reviewed change
 * of behavior; a framework migration must never rewrite it.
 */
@Timeout(600)
class HttpCharacterizationTest {
    @TempDir lateinit var directory: Path

    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    @Test
    fun `every declared route keeps its recorded answer`() {
        val downloads = Files.createDirectories(directory.resolve("downloads")).toRealPath()
        // The runner cannot start, as the unreachable runner the reference was recorded with.
        Files.writeString(RunnerFixture.outage(directory), "down")
        val recorded =
            TestServer.start(directory, downloads, clock = recordedDay()).use { server ->
                Sweep(server, downloads).run()
            }
        val reference = projectRoot().resolve(REFERENCE)
        if (System.getProperty("manga.characterization.record") == "true") {
            Files.createDirectories(reference.parent)
            Files.writeString(reference, TestJson.writePretty(JsonArray(recorded)) + "\n")
            return
        }
        check(Files.exists(reference)) { "Missing $REFERENCE; record it with -Dmanga.characterization.record=true" }
        val expected = TestJson.readTree(Files.readString(reference)).element as JsonArray
        val differences = mutableListOf<String>()
        val byKey = expected.associateBy { call(it) }
        recorded.forEach { actual ->
            val key = call(actual)
            val wanted = byKey[key]
            if (wanted == null) {
                differences += "$key: not in the reference"
            } else if (wanted != actual) {
                differences += "$key:\n  expected ${TestJson.write(wanted)}\n  actual   ${TestJson.write(actual)}"
            }
        }
        val calls = recorded.map(::call).toSet()
        byKey.keys.filterNot(calls::contains).forEach { differences += "$it: recorded but not called" }
        if (differences.isNotEmpty()) {
            fail<Unit>(
                "${differences.size} answers differ from the reference:\n" + differences.joinToString("\n"),
            )
        }
        assertEquals(expected.size, recorded.size)
    }

    private fun call(entry: JsonElement): String = ((entry as JsonObject)["call"] as JsonPrimitive).content

    /**
     * A UTC clock that starts at [RECORDED_DAY] and runs from there. The next check of each work is
     * planned from the date, so on another day the manual check could visit the seeded works in
     * another order.
     */
    private fun recordedDay(): Clock = Clock.offset(Clock.system(ZoneOffset.UTC), Duration.between(Instant.now(), RECORDED_DAY))

    private inner class Sweep(
        private val server: TestServer,
        private val downloads: Path,
    ) {
        private val entries = mutableListOf<JsonObject>()
        private val replacements = mutableListOf<Pair<String, String>>()

        fun run(): List<JsonObject> {
            val admin = TestSessions.signIn("${server.base}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val created = send("POST", "/api/users", """{"username":"leitor","password":"leitor-password","role":"reader"}""", admin)
            check(created.status == 200) { String(created.body) }
            val reader = TestSessions.signIn("${server.base}/api", "/auth/login", "leitor", "leitor-password")
            val keyResponse = send("POST", "/api/me/reading-api-keys", """{"name":"Phone"}""", reader)
            val key = TestJson.readTree(keyResponse.body).path("secret").asString()

            val seed = ReadingLibraryFixture(server, downloads).also { it.install() }
            val work = seed.library.add(seed.snapshot("Work", "manga", listOf("ch2" to "2", "ch1" to "1")))
            seed.library.add(seed.snapshot("Empty", "empty", emptyList()))
            send("POST", "/api/me/library/entries", """{"libraryIds":["${work.libraryId}"]}""", reader)
            server
                .get(
                    LibraryCoverStore::class.java,
                ).save(work.libraryId, work.bindingRevision, "image/png", ReadingLibraryFixture.png(8, 8), null)
            seed.complete("job-1", "ch1", cbz = false)
            seed.complete("job-2", "ch2", cbz = true)
            val chapters = TestJson.readTree(send("GET", "/api/reading/v1/manga/${work.libraryId}/chapters", key = key).body)
            val chapterId =
                chapters
                    .path("items")
                    .path(0)
                    .path("id")
                    .asString()
            val pages = TestJson.readTree(send("GET", "/api/reading/v1/chapters/$chapterId/pages", key = key).body)
            val pageId =
                pages
                    .path("items")
                    .path(0)
                    .path("id")
                    .asString()

            // Only values long enough to be unambiguous are replaced inside bodies.
            val opaque =
                listOf(work.libraryId to "<library-id>") +
                    chapters.path("items").mapIndexed { index, item -> item.path("id").asString() to "<chapter-id-$index>" } +
                    pages.path("items").mapIndexed { index, item -> item.path("id").asString() to "<page-id-$index>" }
            opaque.filter { (value, _) -> value.length >= 8 }.forEach { replacements += it }
            replacements += directory.toRealPath().toString() to "<directory>"

            val known =
                mapOf(
                    "sourceId" to ReadingLibraryFixture.SOURCE,
                    "mangaId" to "manga",
                    "libraryId" to work.libraryId,
                    "chapterId" to chapterId,
                    "pageId" to pageId,
                )
            val rules = RoutePolicy.rules.filter { it.pattern != RoutePolicy.DESKTOP_PATH }.sortedBy { "${it.method} ${it.pattern}" }

            // Unknown identities everywhere: what each route answers without credentials and to a reader.
            rules.filter { it.access != RouteAccess.PUBLIC }.forEach { rule ->
                record("anonymous", rule.method, fill(rule.pattern, emptyMap()), body(rule.method), label = "${rule.pattern} unknown")
            }
            rules.filter { it.access == RouteAccess.CURATOR || it.access == RouteAccess.ADMIN }.forEach { rule ->
                val path = fill(rule.pattern, emptyMap())
                record("reader", rule.method, path, body(rule.method), cookie = reader, label = "${rule.pattern} unknown")
            }
            // Reads with the seeded identities, then every write with unknown identities and an empty body.
            rules.filter { it.method == "GET" && it.pattern !in VOLATILE_READS }.forEach { rule ->
                val path =
                    fill(rule.pattern, known) +
                        if (rule.pattern == "/api/me/updates/calendar") "?from=2027-01-01&until=2027-01-02" else ""
                val label = "${rule.pattern} seeded"
                when (rule.authentication) {
                    RouteAuthentication.API_KEY -> record("key", "GET", path, null, key = key, label = label)

                    RouteAuthentication.SESSION -> record("admin", "GET", path, null, cookie = admin, label = label)

                    // OPDS feeds carry the time of each request; OpdsApiTest fixes their answers.
                    RouteAuthentication.OPDS_BASIC -> Unit
                }
            }
            rules.filter { it.method == "GET" && it.pattern.contains('{') }.forEach { rule ->
                val path = fill(rule.pattern, emptyMap())
                val label = "${rule.pattern} unknown"
                when (rule.authentication) {
                    RouteAuthentication.API_KEY -> record("key", "GET", path, null, key = key, label = label)

                    RouteAuthentication.SESSION -> record("admin", "GET", path, null, cookie = admin, label = label)

                    // OPDS feeds carry the time of each request; OpdsApiTest fixes their answers.
                    RouteAuthentication.OPDS_BASIC -> Unit
                }
            }
            record("session-on-key-route", "GET", "/api/reading/v1/manga", null, cookie = admin)
            record("key-on-session-route", "GET", "/api/me", null, key = key)
            listOf("page=0", "page=abc", "size=101").forEach { record("key", "GET", "/api/reading/v1/manga?$it", null, key = key) }
            listOf("/", "/downloads", "/search", "/settings", "/unknown-page").forEach { record("anonymous", "GET", it, null) }
            rules.filter { it.method != "GET" && it.pattern !in WRITE_EXCLUSIONS }.forEach { rule ->
                record(
                    "admin",
                    rule.method,
                    fill(rule.pattern, emptyMap()),
                    body(rule.method),
                    cookie = admin,
                    label = "${rule.pattern} unknown",
                )
            }
            record("admin", "POST", "/api/auth/logout", null, cookie = admin)
            record("after-logout", "GET", "/api/me", null, cookie = admin)
            return entries
        }

        private fun fill(
            pattern: String,
            known: Map<String, String>,
        ) = pattern.replace(Regex("""\{([^}]+)}""")) { known[it.groupValues[1]] ?: "unknown" }

        private fun body(method: String) = if (method == "POST" || method == "PUT") "{}" else null

        private fun send(
            method: String,
            path: String,
            body: String? = null,
            cookie: String? = null,
            key: String? = null,
        ): Answer {
            val builder = HttpRequest.newBuilder(URI(server.base + path)).timeout(Duration.ofSeconds(60))
            if (body != null) builder.header("Content-Type", "application/json")
            if (cookie != null) builder.header("Cookie", cookie)
            if (key != null) builder.header("X-API-Key", key)
            builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
            val response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream())
            val streamed =
                response
                    .headers()
                    .firstValue("Content-Type")
                    .orElse("")
                    .startsWith("text/event-stream")
            val bytes = if (streamed) ByteArray(0).also { response.body().close() } else response.body().use { it.readAllBytes() }
            return Answer(response.statusCode(), response.headers(), bytes)
        }

        private fun record(
            caller: String,
            method: String,
            path: String,
            body: String?,
            cookie: String? = null,
            key: String? = null,
            label: String = path,
        ) {
            val response = send(method, path, body, cookie, key)
            val headers = LinkedHashMap<String, JsonElement>()
            HEADERS.forEach { name ->
                val values = response.headers.allValues(name)
                if (values.isNotEmpty()) {
                    val normalized =
                        values.map { value ->
                            if (name == "set-cookie") value.replace(Regex("""^([^=]+)=[^;]*"""), "$1=<value>") else normalize(value)
                        }
                    headers[name] = JsonPrimitive(normalized.joinToString(" | "))
                }
            }
            entries +=
                JsonObject(
                    linkedMapOf(
                        "call" to JsonPrimitive("$caller $method $label"),
                        "status" to JsonPrimitive(response.status),
                        "headers" to JsonObject(headers),
                        "body" to describe(response),
                    ),
                )
        }

        private fun describe(response: Answer): JsonElement {
            val bytes = response.body
            if (bytes.isEmpty()) return JsonNull
            val type = response.headers.firstValue("Content-Type").orElse("")
            if (type.contains("json")) return normalizeTree(checkNotNull(TestJson.readTree(normalize(String(bytes))).element))
            return JsonObject(
                linkedMapOf(
                    "bytes" to JsonPrimitive(bytes.size),
                    "sha256" to JsonPrimitive(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))),
                ),
            )
        }

        private fun normalize(text: String): String {
            var result = text
            replacements.forEach { (value, placeholder) ->
                result = result.replace(value, placeholder).replace(value.replace("\\", "\\\\"), placeholder)
            }
            return result
                .replace(Regex("""[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"""), "<uuid>")
                .replace(Regex("""mhk_[A-Za-z0-9_\-]+"""), "<api-key>")
                .replace(Regex("""\bmh-[0-9A-HJKMNP-TV-Z]{26}\b"""), "<library-id>")
                .replace(Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?(Z|[+-]\d{2}:\d{2})"""), "<instant>")
                .replace(Regex("""\b[0-9a-f]{32,}\b"""), "<hex>")
        }

        private fun normalizeTree(node: JsonElement): JsonElement =
            when {
                node is JsonObject -> {
                    JsonObject(
                        node.entries.sortedBy { it.key }.associateTo(LinkedHashMap()) { (name, value) ->
                            // The ceilings of runner workers and real-time conversions are the machine's processor count.
                            if (name in PROCESSOR_CEILINGS && (value as? JsonPrimitive)?.longOrNull == PROCESSORS) {
                                name to JsonPrimitive("<available-processors>")
                            } else {
                                name to normalizeTree(value)
                            }
                        },
                    )
                }

                node is JsonArray -> {
                    JsonArray(node.map(::normalizeTree))
                }

                node is JsonPrimitive && !node.isString && node.longOrNull?.let { it in EPOCH_MILLIS } == true &&
                    !node.content.contains('.') -> {
                    JsonPrimitive("<epoch-millis>")
                }

                else -> {
                    node
                }
            }
    }

    private class Answer(
        val status: Int,
        val headers: HttpHeaders,
        val body: ByteArray,
    )

    private fun projectRoot(): Path = Path.of(checkNotNull(System.getProperty("manga.project.root")) { "manga.project.root is not set" })

    private companion object {
        const val REFERENCE = "backend/server/src/test/resources/characterization/http-reference.json"
        val PROCESSORS = Runtime.getRuntime().availableProcessors().toLong()
        val HEADERS =
            listOf("content-type", "cache-control", "content-disposition", "set-cookie", "location", "www-authenticate", "retry-after")

        /** Reads of the in-memory log buffer, whose records and cursors differ on every run; see LogApiTest. */
        val VOLATILE_READS = setOf("/api/logs", "/api/logs/export")

        /** Answer fields whose value is the processor count of the recording machine. */
        val PROCESSOR_CEILINGS = setOf("maxWorkers", "maxSlots")

        /** Writes that would end the administrator session or need a runner are exercised separately. */
        val WRITE_EXCLUSIONS = setOf("/api/auth/logout")

        /** Clock readings between 2001 and 2128, so small counters and sizes stay as recorded. */
        val EPOCH_MILLIS = 1_000_000_000_000L..5_000_000_000_000L

        /**
         * The day the server runs on, at noon. The seeded "Empty" is due a week after its admission,
         * before "Work": its chapters were first seen in 1970 and its 28-day cycle from then ends 18
         * days after this day.
         */
        val RECORDED_DAY: Instant = Instant.parse("2026-01-25T12:00:00Z")
    }
}
