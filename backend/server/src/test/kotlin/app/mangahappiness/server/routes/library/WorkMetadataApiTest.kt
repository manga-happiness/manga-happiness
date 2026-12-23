package app.mangahappiness.server.routes.library

import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.server.testing.ReadingLibraryFixture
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
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

/** What curators choose for a work through the application API, and how every reader of it sees the choice. */
@Timeout(120)
class WorkMetadataApiTest {
    @TempDir lateinit var directory: Path
    private val downloads by lazy { Files.createDirectories(directory.resolve("downloads")).toRealPath() }
    private val http = HttpClient.newHttpClient()

    private fun call(
        app: TestServer,
        path: String,
        method: String = "GET",
        body: Any? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<ByteArray> {
        val publisher =
            when (body) {
                null -> HttpRequest.BodyPublishers.noBody()
                is ByteArray -> HttpRequest.BodyPublishers.ofByteArray(body)
                else -> HttpRequest.BodyPublishers.ofString(body.toString())
            }
        val request = HttpRequest.newBuilder(URI("${app.base}$path")).header("Origin", app.base).method(method, publisher)
        request.header("Content-Type", if (body is ByteArray) "text/plain" else "application/json")
        headers.forEach(request::header)
        return http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun HttpResponse<ByteArray>.tree() = TestJson.readTree(String(body()))

    private fun HttpResponse<ByteArray>.code() = tree().path("code").asString()

    @Test
    fun `a chosen name description and cover reach every screen and API and only curators change them`() {
        TestServer.start(directory, downloads, mapOf("manga.scheduler-enabled" to "true")).use { app ->
            val api = "${app.base}/api"
            val admin = mapOf("Cookie" to TestSessions.signIn(api, "/setup", TestSessions.ADMIN, TestSessions.PASSWORD))
            listOf("reader", "curator").forEach { role ->
                assertEquals(
                    200,
                    call(
                        app,
                        "/api/users",
                        "POST",
                        """{"username":"$role","password":"$role-password","role":"$role"}""",
                        admin,
                    ).statusCode(),
                )
            }
            val reader = mapOf("Cookie" to TestSessions.signIn(api, "/auth/login", "reader", "reader-password"))
            val curator = mapOf("Cookie" to TestSessions.signIn(api, "/auth/login", "curator", "curator-password"))
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            val entry = seed.library.add(seed.snapshot("Ore dake", "manga", listOf("ch1" to "1")))
            seed.complete("job-1", "ch1", cbz = true)
            val id = entry.libraryId
            val users = app.get(UserStore::class.java)
            app.get(PersonalLibraryStore::class.java).add(users.users().first { it.username.value == "reader" }.id, setOf(id))

            val path = "/api/library/entries/$id"
            val before = call(app, path, headers = curator).tree()
            val revision = before.path("metadata").path("revision").asInt()
            assertFalse(before.path("metadata").path("titleChosen").asBoolean())
            val edit =
                """{"revision":$revision,"title":"Solo Leveling","description":"<b>texto</b>",""" +
                    """"alternativeTitles":["Eu Subo de Nível"]}"""
            assertEquals(403, call(app, "$path/metadata", "PUT", edit, reader).statusCode())
            assertEquals(403, call(app, "$path/cover", "PUT", PNG, reader).statusCode())
            assertEquals(
                "Ore dake",
                call(app, path, headers = reader)
                    .tree()
                    .path("manga")
                    .path("title")
                    .asString(),
            )

            val edited = call(app, "$path/metadata", "PUT", edit, curator)
            assertEquals(200, edited.statusCode(), String(edited.body()))
            assertEquals(
                "Solo Leveling",
                edited
                    .tree()
                    .path("manga")
                    .path("title")
                    .asString(),
            )
            assertEquals(
                "Ore dake",
                edited
                    .tree()
                    .path("metadata")
                    .path("sourceTitle")
                    .asString(),
            )
            assertTrue(
                edited
                    .tree()
                    .path("metadata")
                    .path("titleChosen")
                    .asBoolean(),
            )
            // The stale editor gets a conflict and changes nothing.
            val stale = call(app, "$path/metadata", "PUT", edit.replace("Solo Leveling", "Bia"), curator)
            assertEquals(409, stale.statusCode())
            assertEquals("STALE_WORK_METADATA", stale.code())
            for ((invalid, code) in listOf(
                """{"revision":${revision + 1},"title":"  ","alternativeTitles":[]}""" to "INVALID_WORK_TITLE",
                """{"revision":${revision + 1},"title":"${"x".repeat(501)}","alternativeTitles":[]}""" to "INVALID_WORK_TITLE",
                """{"revision":${revision + 1},"description":"${"x".repeat(20_001)}","alternativeTitles":[]}""" to
                    "INVALID_WORK_DESCRIPTION",
                """{"revision":${revision + 1},"alternativeTitles":[" "]}""" to "INVALID_WORK_TITLE",
            )) {
                val refused = call(app, "$path/metadata", "PUT", invalid, curator)
                assertEquals(400, refused.statusCode())
                assertEquals(code, refused.code())
            }

            // Readers see the names and the text as written, without the source's values.
            val seen = call(app, path, headers = reader).tree()
            assertEquals("Solo Leveling", seen.path("manga").path("title").asString())
            assertEquals("<b>texto</b>", seen.path("manga").path("description").asString())
            assertEquals(setOf("Ore dake", "Eu Subo de Nível"), seen.path("alternativeTitles").map { it.asString() }.toSet())
            assertTrue(seen.path("metadata").let { it.isMissingNode || it.isNull })

            // Every library search finds the work by the old name, once and under the new one.
            for (list in listOf("/api/library?q=ore%20dake" to curator, "/api/me/library?q=NIVEL" to reader)) {
                val items = call(app, list.first, headers = list.second).tree().path("items")
                assertEquals(listOf("Solo Leveling"), items.map { it.path("title").asString() }, list.first)
            }
            val works = call(app, "/api/imports/chapters/works", headers = curator).tree().path(0)
            assertEquals(setOf("Ore dake", "Eu Subo de Nível"), works.path("alternativeTitles").map { it.asString() }.toSet())

            // The download folder keeps the name it was created with: only its id matters.
            val folder = "Ore dake [$id]"
            val deadline = System.nanoTime() + 60_000_000_000
            while (folders() != setOf(folder) && System.nanoTime() < deadline) Thread.sleep(50)
            assertEquals(setOf(folder), folders())

            // The reading API and OPDS show the chosen name and search by the others.
            val created =
                call(app, "/api/me/reading-api-keys", "POST", """{"name":"client","scopes":["reading","opds"]}""", reader)
            assertEquals(201, created.statusCode(), String(created.body()))
            val key = mapOf("X-API-Key" to created.tree().path("secret").asString())
            val found = call(app, "/api/reading/v1/manga?q=ore%20dake", headers = key).tree().path("items")
            assertEquals(listOf("Solo Leveling"), found.map { it.path("title").asString() })
            val manga = call(app, "/api/reading/v1/manga/${found.path(0).path("id").asString()}", headers = key).tree()
            assertEquals("Solo Leveling", manga.path("title").asString())
            assertEquals(setOf("Ore dake", "Eu Subo de Nível"), manga.path("alternativeTitles").map { it.asString() }.toSet())
            assertEquals(200, call(app, "/api/settings/opds", "PUT", """{"allowed":true}""", admin).statusCode())
            val basic = "Basic " + Base64.getEncoder().encodeToString("opds:${key.getValue("X-API-Key")}".encodeToByteArray())
            val feed = call(app, "/api/opds/v1.2/library?q=nivel", headers = mapOf("Authorization" to basic))
            assertEquals(200, feed.statusCode())
            assertTrue(String(feed.body()).contains("<title>Solo Leveling"), String(feed.body()))

            // A cover by its content, whatever its declared type; anything else keeps the previous one.
            val html = call(app, "$path/cover", "PUT", "<html></html>".encodeToByteArray(), curator)
            assertEquals(400, html.statusCode())
            assertEquals("INVALID_COVER_FILE", html.code())
            val large = call(app, "$path/cover", "PUT", PNG + ByteArray(8 * 1024 * 1024), curator)
            assertEquals(400, large.statusCode())
            assertEquals("COVER_FILE_TOO_LARGE", large.code())
            val uploaded = call(app, "$path/cover", "PUT", PNG, curator)
            assertEquals(200, uploaded.statusCode(), String(uploaded.body()))
            val coverUrl = uploaded.tree().path("coverUrl").asString()
            val cover = call(app, coverUrl, headers = reader)
            assertEquals("image/png", cover.headers().firstValue("Content-Type").orElse(""))
            assertTrue(PNG.contentEquals(cover.body()))
            assertEquals(
                coverUrl,
                call(app, path, headers = reader)
                    .tree()
                    .path("manga")
                    .path("coverUrl")
                    .asString(),
            )
            assertTrue(
                call(app, path, headers = curator)
                    .tree()
                    .path("metadata")
                    .path("coverChosen")
                    .asBoolean(),
            )

            // Back to the source's values.
            val current =
                call(app, path, headers = curator)
                    .tree()
                    .path("metadata")
                    .path("revision")
                    .asInt()
            val back = call(app, "$path/metadata", "PUT", """{"revision":$current,"alternativeTitles":[]}""", curator).tree()
            assertEquals("Ore dake", back.path("manga").path("title").asString())
            assertEquals(listOf("Solo Leveling"), back.path("alternativeTitles").map { it.asString() })
            assertEquals(
                404,
                call(
                    app,
                    "/api/library/entries/mh-missing/metadata",
                    "PUT",
                    """{"revision":1,"alternativeTitles":[]}""",
                    curator,
                ).statusCode(),
            )
        }
    }

    private fun folders(): Set<String> =
        Files.list(downloads.resolve("library")).use { list -> list.map { it.fileName.toString() }.toList().toSet() }

    private companion object {
        val PNG: ByteArray =
            Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==",
            )
    }
}
