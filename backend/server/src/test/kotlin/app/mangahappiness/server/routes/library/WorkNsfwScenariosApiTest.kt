package app.mangahappiness.server.routes.library

import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.server.events.LibraryEvents
import app.mangahappiness.server.testing.RunnerFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * The NSFW classification end to end, with the controlled source installed as NSFW and two regular
 * works of an uninstalled source: admission, lists, searches, editing, bulk disable and the reading API.
 */
@Timeout(180)
class WorkNsfwScenariosApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()
    private val upstream = "9007199254740993"

    private fun TestServer.call(
        path: String,
        cookie: String? = null,
        method: String = "GET",
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI("$base/api$path")).timeout(Duration.ofSeconds(60))
        cookie?.let { builder.header("Cookie", it) }
        if (body != null) builder.header("Content-Type", "application/json")
        headers.forEach(builder::header)
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.tree() = TestJson.readTree(body())

    /**
     * Whether the library revision passes [before] within a few seconds: the hook that advances it
     * runs once the response was sent, so the client may read the answer just before it.
     */
    private fun LibraryEvents.advancedPast(before: Long): Boolean {
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (revision() <= before && System.nanoTime() < deadline) Thread.sleep(10)
        return revision() > before
    }

    private fun HttpResponse<String>.titles(): List<String> = tree().path("items").map { it.path("title").asString() }

    private fun regular(
        app: TestServer,
        mangaId: String,
    ): String =
        app
            .get(LibraryRepository::class.java)
            .add(
                CatalogSnapshot(
                    MangaDetails(
                        Manga(SourceReference("other.source", mangaId, """{"id":"$mangaId"}"""), "Work $mangaId"),
                        listOf(
                            Chapter(SourceReference("other.source", "$mangaId-1", """{"id":"$mangaId-1"}"""), mangaId, "Capítulo 1", "1"),
                        ),
                    ),
                    1,
                ),
            ).libraryId

    private fun query(vararg values: Pair<String, String>) =
        values.joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, StandardCharsets.UTF_8)}" }

    @Test
    fun `classification drives every list without blocking direct access`() {
        val control = Files.writeString(directory.resolve("control.json"), "{}")
        TestServer
            .start(
                directory,
                properties =
                    mapOf(
                        "manga.data-directory" to directory.resolve("business").toString(),
                        "manga.download-directory" to directory.resolve("downloads").toString(),
                        "manga.scheduler-enabled" to "false",
                    ),
            ).use { app ->
                RunnerFixture.install(app, directory.resolve("business"), control, nsfw = true)
                val admin = TestSessions.cookie(app)
                val created = app.call("/users", admin, "POST", """{"username":"lia","password":"lia-password","role":"reader"}""")
                assertEquals(200, created.statusCode(), created.body())
                val reader = TestSessions.signIn("${app.base}/api", "/auth/login", "lia", "lia-password")

                // A result of an NSFW source outside the library is NSFW.
                val found = app.call("/catalog/test.kotlin/search", admin, "POST", """{"query":"Controlled"}""")
                assertEquals(200, found.statusCode(), found.body())
                assertTrue(
                    found
                        .tree()
                        .path("items")
                        .path(0)
                        .path("nsfw")
                        .asBoolean(),
                )

                // Propagation is on by default: the admission copies the source's value.
                val saved = app.call("/library/test.kotlin/$upstream", admin, "PUT").tree().path("manga")
                val adult = saved.path("libraryId").asString()
                assertEquals("YES", saved.path("nsfwClassification").asString())
                assertTrue(saved.path("nsfw").asBoolean())
                val b = regular(app, "b-work")
                val c = regular(app, "c-work")
                assertEquals(
                    "NO",
                    app
                        .call("/library/entries/$b", admin)
                        .tree()
                        .path("manga")
                        .path("nsfwClassification")
                        .asString(),
                )

                // Server library: the switch filters before counting and paginating, with title, category and status.
                val all = app.call("/library?" + query("page" to "1", "hideNsfw" to "false"), admin).tree()
                assertEquals(3, all.path("total").asInt())
                val hidden = app.call("/library?" + query("page" to "1", "hideNsfw" to "true"), admin)
                assertEquals(2, hidden.tree().path("total").asInt())
                assertEquals(listOf("Work b-work", "Work c-work"), hidden.titles())
                assertEquals(
                    listOf("Work c-work"),
                    app.call("/library?" + query("q" to "c-work", "hideNsfw" to "true"), admin).titles(),
                )
                val category =
                    app
                        .call("/categories", admin, "POST", """{"name":"Semanal"}""")
                        .tree()
                        .path("id")
                        .asString()
                for (id in listOf(adult, c)) {
                    val assigned = app.call("/library/entries/$id/categories", admin, "PUT", """{"categoryIds":["$category"]}""")
                    assertEquals(200, assigned.statusCode(), assigned.body())
                }
                assertEquals(
                    2,
                    app
                        .call("/library?" + query("categories" to category, "hideNsfw" to "false"), admin)
                        .tree()
                        .path("total")
                        .asInt(),
                )
                assertEquals(
                    listOf("Work c-work"),
                    app.call("/library?" + query("categories" to category, "hideNsfw" to "true"), admin).titles(),
                )
                assertEquals(
                    listOf("Work b-work", "Work c-work"),
                    app.call("/library?" + query("statuses" to "unread", "hideNsfw" to "true"), admin).titles(),
                )

                // Personal library and "Adicionar obras" of the reader.
                assertEquals(
                    2,
                    app
                        .call("/me/library/eligible?" + query("hideNsfw" to "true"), reader)
                        .tree()
                        .path("total")
                        .asInt(),
                )
                assertEquals(
                    3,
                    app
                        .call("/me/library/eligible?" + query("hideNsfw" to "false"), reader)
                        .tree()
                        .path("total")
                        .asInt(),
                )
                val added = app.call("/me/library/entries", reader, "POST", """{"libraryIds":["$adult","$b","$c"]}""")
                assertTrue(added.statusCode() in 200..299, added.body())
                assertEquals(
                    2,
                    app
                        .call("/me/library?" + query("hideNsfw" to "true"), reader)
                        .tree()
                        .path("total")
                        .asInt(),
                )
                assertEquals(
                    3,
                    app
                        .call("/me/library?" + query("hideNsfw" to "false"), reader)
                        .tree()
                        .path("total")
                        .asInt(),
                )

                // Editing: curators and administrators only, refused when another write changed it first, and
                // every change advances the library revision the events stream sends to the other tabs.
                val events = app.components.library.changes
                val before = events.revision()
                val body = """{"value":"NO","expected":"YES"}"""
                assertEquals(403, app.call("/library/entries/$adult/nsfw", reader, "PUT", body).statusCode())
                val edited = app.call("/library/entries/$adult/nsfw", admin, "PUT", body)
                assertEquals(200, edited.statusCode(), edited.body())
                assertFalse(edited.tree().path("nsfw").asBoolean())
                assertTrue(events.advancedPast(before))
                val stale = app.call("/library/entries/$adult/nsfw", admin, "PUT", body)
                assertEquals(409, stale.statusCode(), stale.body())
                assertEquals("STALE_WORK_NSFW", stale.tree().path("code").asString())

                // A library work classified as No is not NSFW in the search of an NSFW source.
                val again = app.call("/catalog/test.kotlin/search", admin, "POST", """{"query":"Controlled"}""")
                assertFalse(
                    again
                        .tree()
                        .path("items")
                        .path(0)
                        .path("nsfw")
                        .asBoolean(),
                )
                assertEquals(
                    3,
                    app
                        .call("/library?" + query("hideNsfw" to "true"), admin)
                        .tree()
                        .path("total")
                        .asInt(),
                )

                // Inheriting follows the installed source again; details still open for everyone.
                val inherited = app.call("/library/entries/$adult/nsfw", admin, "PUT", """{"value":"INHERIT","expected":"NO"}""")
                assertTrue(inherited.tree().path("nsfw").asBoolean())
                val details = app.call("/library/entries/$adult", reader)
                assertEquals(200, details.statusCode(), details.body())
                assertEquals(
                    "INHERIT",
                    details
                        .tree()
                        .path("manga")
                        .path("nsfwClassification")
                        .asString(),
                )
                assertTrue(
                    details
                        .tree()
                        .path("manga")
                        .path("nsfw")
                        .asBoolean(),
                )

                // The reading API lists every work with its effective value and never filters.
                val key = app.call("/me/reading-api-keys", reader, "POST", """{"name":"Phone"}""")
                assertEquals(201, key.statusCode(), key.body())
                val secret = key.tree().path("secret").asString()
                val catalog = app.call("/reading/v1/manga", headers = mapOf("X-API-Key" to secret))
                assertEquals(200, catalog.statusCode(), catalog.body())
                val nsfw = catalog.tree().path("items").associate { it.path("id").asString() to it.path("nsfw").asBoolean() }
                assertEquals(mapOf(adult to true, b to false, c to false), nsfw)
                assertTrue(
                    app
                        .call("/reading/v1/manga/$adult", headers = mapOf("X-API-Key" to secret))
                        .tree()
                        .path("nsfw")
                        .asBoolean(),
                )

                // Bulk disable classifies every current work as No and advances the revision.
                val revision = events.revision()
                val disabled = app.call("/settings/work-nsfw/disable-all", admin, "POST", "{}")
                assertEquals(200, disabled.statusCode(), disabled.body())
                assertEquals(1, disabled.tree().path("changed").asInt())
                assertTrue(events.advancedPast(revision))
                assertEquals(
                    3,
                    app
                        .call("/library?" + query("hideNsfw" to "true"), admin)
                        .tree()
                        .path("total")
                        .asInt(),
                )
            }
    }
}
