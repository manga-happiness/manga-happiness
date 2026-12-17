package app.mangahappiness.server.routes.readingapi

import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.services.ReadingProgressService
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import app.mangahappiness.server.http.session
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64
import java.util.HexFormat

/**
 * The reading API over HTTP: personal keys managed with the session, consumption only with
 * `X-API-Key`, and the library served from local verified files.
 */
@Timeout(180)
class ReadingApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson
    private val http = HttpClient.newHttpClient()
    private val secrets = mutableSetOf<String>()
    private val downloads by lazy { Files.createDirectories(directory.resolve("downloads")).toRealPath(NOFOLLOW_LINKS) }

    private fun start(): TestServer =
        TestServer.start(
            directory,
            properties =
                mapOf(
                    "manga.data-directory" to directory.resolve("business").toString(),
                    "manga.download-directory" to downloads.toString(),
                    "manga.scheduler-enabled" to "false",
                ),
        )

    private fun TestServer.base() = "http://127.0.0.1:$port"

    private fun TestServer.call(
        path: String,
        method: String = "GET",
        body: String? = null,
        cookie: String? = null,
        key: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<ByteArray> {
        val target = if (path.startsWith("http")) URI(path) else URI(base() + path)
        val builder = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(60))
        if (body != null) builder.header("Content-Type", "application/json")
        if (cookie != null) builder.header("Cookie", cookie)
        if (key != null) builder.header("X-API-Key", key)
        headers.forEach(builder::header)
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray()).also { response ->
            val text = String(response.body())
            secrets.forEach { assertFalse(text.contains(it), "$path exposed a secret") }
        }
    }

    private fun HttpResponse<ByteArray>.tree(): JsonNode = json.readTree(body())

    private fun JsonNode.items(): List<JsonNode> = (0 until size()).map(::path)

    private fun HttpResponse<ByteArray>.code(): String = tree().path("code").asString()

    private fun HttpResponse<ByteArray>.header(name: String): String = headers().firstValue(name).orElse("")

    private fun TestServer.reader(
        admin: String,
        name: String,
        role: String = "reader",
    ): Pair<String, String> {
        val created = call("/api/users", "POST", """{"username":"$name","password":"$name-password","role":"$role"}""", admin)
        assertEquals(200, created.statusCode(), String(created.body()))
        val cookie = TestSessions.signIn("${base()}/api", "/auth/login", name, "$name-password")
        return created.tree().path("id").asString() to cookie
    }

    /** Creates a key with the session; the secret is then watched in every later response. */
    private fun TestServer.key(
        cookie: String,
        name: String,
    ): Pair<String, String> {
        val created = call("/api/me/reading-api-keys", "POST", """{"name":"$name"}""", cookie)
        assertEquals(201, created.statusCode(), String(created.body()))
        assertTrue(created.header("Cache-Control").contains("no-store"))
        assertTrue(created.headers().allValues("Set-Cookie").isEmpty())
        val secret = created.tree().path("secret").asString()
        assertTrue(secret.startsWith("mhk_"))
        assertTrue(
            created
                .tree()
                .path("key")
                .path("revokedAt")
                .isMissingNode,
        )
        assertEquals(
            name,
            created
                .tree()
                .path("key")
                .path("name")
                .asString(),
        )
        return created
            .tree()
            .path("key")
            .path("id")
            .asString() to secret.also { secrets += it }
    }

    @Test
    fun `personal keys are managed with the session and authenticate only the reading API`() {
        start().use { app ->
            val admin = TestSessions.signIn("${app.base()}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val (readerId, reader) = app.reader(admin, "leitor")
            val (_, other) = app.reader(admin, "outro", "curator")
            val (phoneId, phone) = app.key(reader, "Phone")
            val (_, tablet) = app.key(reader, "Tablet")
            val route = "/api/me/reading-api-keys"
            val keyRoute = "$route/$phoneId"
            val disable = """{"scope":"reading","enabled":false}"""
            val empty = app.call(route, "POST", """{"name":"No access","scopes":[]}""", reader)
            assertEquals(201, empty.statusCode())
            val emptyScopes = empty.tree().path("key").path("scopes")
            assertTrue(emptyScopes.isArray)
            assertEquals(0, emptyScopes.size())
            val emptySecret = empty.tree().path("secret").asString()
            secrets += emptySecret
            assertEquals(401, app.call("/api/reading/v1/manga", key = emptySecret).statusCode())
            val emptyId =
                empty
                    .tree()
                    .path("key")
                    .path("id")
                    .asString()
            assertEquals(204, app.call("$route/$emptyId", "DELETE", cookie = reader).statusCode())
            assertEquals(
                "API_KEY_INVALID_SCOPE",
                app.call(route, "POST", """{"name":"Unknown","scopes":["unknown"]}""", reader).code(),
            )
            assertEquals(
                "API_KEY_INVALID_SCOPE",
                app.call(keyRoute, "PATCH", """{"scope":"unknown","enabled":true}""", reader).code(),
            )
            assertEquals("API_KEY_NOT_FOUND", app.call(keyRoute, "PATCH", disable, other).code())
            assertEquals(401, app.call(keyRoute, "PATCH", disable, key = phone).statusCode())

            repeat(2) {
                val edited = app.call(keyRoute, "PATCH", disable, reader)
                assertEquals(200, edited.statusCode())
                assertTrue(edited.header("Cache-Control").contains("no-store"))
                assertTrue(edited.tree().path("secret").isMissingNode)
                assertEquals(phoneId, edited.tree().path("id").asString())
                assertTrue(edited.tree().path("scopes").isArray)
                assertEquals(0, edited.tree().path("scopes").size())
            }
            val enabled = app.call(keyRoute, "PATCH", """{"scope":"reading","enabled":true}""", reader)
            val scopes =
                enabled
                    .tree()
                    .path("scopes")
                    .items()
                    .map { it.asString() }
            assertEquals(listOf("reading"), scopes)
            val (_, adminKey) = app.key(admin, "Admin device")

            val listed = app.call("/api/me/reading-api-keys", cookie = reader)
            assertEquals(200, listed.statusCode())
            assertTrue(listed.header("Cache-Control").contains("no-store"))
            assertEquals(
                listOf("Phone", "Tablet"),
                (0 until listed.tree().size()).map {
                    listed
                        .tree()
                        .path(it)
                        .path("name")
                        .asString()
                },
            )
            assertTrue(
                listed
                    .tree()
                    .path(0)
                    .path("secret")
                    .isMissingNode,
            )
            assertEquals(
                emptyList<String>(),
                app
                    .call("/api/me/reading-api-keys", cookie = other)
                    .tree()
                    .items()
                    .map { it.path("name").asString() },
            )
            assertEquals(400, app.call("/api/me/reading-api-keys", "POST", """{"name":"  "}""", reader).statusCode())
            assertEquals("API_KEY_INVALID_NAME", app.call("/api/me/reading-api-keys", "POST", """{"name":""}""", reader).code())

            // Mutations keep the origin check.
            val crossSite =
                app.call(
                    "/api/me/reading-api-keys",
                    "POST",
                    """{"name":"Evil"}""",
                    reader,
                    headers =
                        mapOf("Origin" to "https://evil.example"),
                )
            assertEquals(403, crossSite.statusCode())
            assertEquals(
                403,
                app
                    .call(
                        "/api/me/reading-api-keys/$phoneId",
                        "DELETE",
                        cookie = reader,
                        headers = mapOf("Origin" to "https://evil.example"),
                    ).statusCode(),
            )
            assertEquals(2, app.call("/api/me/reading-api-keys", cookie = reader).tree().size())

            // Every role reads with a key; nothing but the key authenticates the reading API.
            for (key in listOf(phone, tablet, adminKey)) {
                val catalog = app.call("/api/reading/v1/manga", key = key)
                assertEquals(200, catalog.statusCode(), String(catalog.body()))
                assertTrue(catalog.header("Cache-Control").contains("no-store"))
                assertTrue(catalog.headers().allValues("Set-Cookie").isEmpty())
            }
            for ((cookie, key) in listOf(
                reader to null,
                admin to null,
                reader to "mhk_" + "A".repeat(43),
                null to "",
                null to phone + "x",
            )) {
                val refused = app.call("/api/reading/v1/manga", cookie = cookie, key = key)
                assertEquals(401, refused.statusCode(), "$cookie / $key")
                assertEquals("UNAUTHENTICATED", refused.code())
                assertTrue(refused.header("Cache-Control").contains("no-store"))
                assertTrue(refused.headers().allValues("Set-Cookie").isEmpty(), "a reading request must not touch the session cookie")
            }

            // A key alone never manages keys, the library, downloads, interventions, settings or users, even an administrator's.
            for ((method, path) in listOf(
                "GET" to "/api/me",
                "GET" to "/api/me/reading-api-keys",
                "POST" to "/api/me/reading-api-keys",
                "DELETE" to "/api/me/reading-api-keys/$phoneId",
                "POST" to "/api/downloads",
                "PUT" to "/api/library/test.kotlin/manga",
                "DELETE" to "/api/library/entries/lib-unknown",
                "POST" to "/api/interventions/unknown/access",
                "GET" to "/api/settings",
                "PUT" to "/api/settings",
                "GET" to "/api/users",
                "POST" to "/api/users",
                "GET" to "/api/reader/chapters?sourceId=a&mangaId=b&chapterId=c",
            )) {
                for (key in listOf(adminKey, phone)) {
                    val refused = app.call(path, method, if (method == "GET" || method == "DELETE") null else "{}", key = key)
                    assertEquals(401, refused.statusCode(), "$method $path")
                    assertEquals("UNAUTHENTICATED", refused.code(), "$method $path")
                }
            }
            assertEquals(3, app.call("/api/users", cookie = admin).tree().size())
            assertEquals(2, app.call("/api/me/reading-api-keys", cookie = reader).tree().size())

            // Another user cannot revoke the key; its owner revokes it alone, effective on the next request.
            assertEquals(404, app.call("/api/me/reading-api-keys/$phoneId", "DELETE", cookie = other).statusCode())
            assertEquals("API_KEY_NOT_FOUND", app.call("/api/me/reading-api-keys/$phoneId", "DELETE", cookie = admin).code())
            assertEquals(200, app.call("/api/reading/v1/manga", key = phone).statusCode())
            val revoked = app.call("/api/me/reading-api-keys/$phoneId", "DELETE", cookie = reader)
            assertEquals(204, revoked.statusCode())
            assertTrue(revoked.header("Cache-Control").contains("no-store"))
            assertEquals(401, app.call("/api/reading/v1/manga", key = phone).statusCode())
            assertEquals(200, app.call("/api/reading/v1/manga", key = tablet).statusCode())
            // A revoked key is deleted: it leaves the list and cannot be revoked again.
            assertEquals(
                listOf("Tablet"),
                app
                    .call("/api/me/reading-api-keys", cookie = reader)
                    .tree()
                    .items()
                    .map { it.path("name").asString() },
            )
            assertEquals(404, app.call("/api/me/reading-api-keys/$phoneId", "DELETE", cookie = reader).statusCode())

            // Disabling revokes every key for good; re-enabling needs new keys; removal removes them.
            assertEquals(200, app.call("/api/users/$readerId", "PUT", """{"disabled":true}""", admin).statusCode())
            assertEquals(401, app.call("/api/reading/v1/manga", key = tablet).statusCode())
            assertEquals(200, app.call("/api/users/$readerId", "PUT", """{"disabled":false}""", admin).statusCode())
            assertEquals(401, app.call("/api/reading/v1/manga", key = tablet).statusCode())
            val again = TestSessions.signIn("${app.base()}/api", "/auth/login", "leitor", "leitor-password")
            val (_, renewed) = app.key(again, "New phone")
            assertEquals(200, app.call("/api/reading/v1/manga", key = renewed).statusCode())
            assertTrue(app.call("/api/users/$readerId", "DELETE", cookie = admin).statusCode() in 200..299)
            assertEquals(401, app.call("/api/reading/v1/manga", key = renewed).statusCode())
            assertEquals(200, app.call("/api/reading/v1/manga", key = adminKey).statusCode())
        }
    }

    @Test
    fun `the reading API serves library metadata, local covers and verified pages by documented links`() {
        start().use { app ->
            val admin = TestSessions.signIn("${app.base()}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val (readerId, reader) = app.reader(admin, "leitor")
            val (keyId, key) = app.key(reader, "Phone")
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            val library = seed.library
            val queue = seed.queue
            val work = library.add(seed.snapshot("Work", "manga", listOf("ch2" to "2", "ch1" to "1")))
            val empty = library.add(seed.snapshot("Empty", "empty", emptyList()))
            assertEquals(
                204,
                app
                    .call(
                        "/api/me/library/entries",
                        "POST",
                        """{"libraryIds":["${work.libraryId}","${empty.libraryId}"]}""",
                        reader,
                    ).statusCode(),
            )
            val cover = ReadingLibraryFixture.png(8, 8)
            assertNotNull(app.get(LibraryCoverStore::class.java).save(work.libraryId, work.bindingRevision, "image/png", cover, null))
            val first = seed.complete("job-1", "ch1", cbz = false)
            seed.complete("job-2", "ch2", cbz = true)
            val jobs = queue.jobs().size
            val apiBase = URI("${app.base()}/api/reading/v1/")

            val catalog = app.call("/api/reading/v1/manga?size=1", key = key)
            assertEquals(200, catalog.statusCode())
            assertEquals(
                listOf("Empty"),
                catalog
                    .tree()
                    .path("items")
                    .items()
                    .map { it.path("title").asString() },
            )
            assertTrue(catalog.tree().path("hasNextPage").asBoolean())
            assertTrue(
                catalog
                    .tree()
                    .path("items")
                    .path(0)
                    .path("coverUrl")
                    .isNull,
            )
            val searched = app.call("/api/reading/v1/manga?q=wor&page=1&size=20", key = key).tree()
            assertFalse(searched.path("hasNextPage").asBoolean())
            val summary = searched.path("items").items().single()
            assertEquals(work.libraryId, summary.path("id").asString())
            val invalidQueries =
                listOf("page=0", "page=abc", "size=101", "size=-1", "downloaded=yes", "downloaded=TRUE", "downloaded=1", "downloaded=")
            for (invalid in invalidQueries) {
                val refused = app.call("/api/reading/v1/manga?$invalid", key = key)
                assertEquals(400, refused.statusCode(), invalid)
                assertEquals("INVALID_REQUEST", refused.code())
            }

            // downloaded=true keeps only works with readable chapters, before the pages and with the search.
            fun titles(query: String): Pair<List<String>, Boolean> {
                val response = app.call("/api/reading/v1/manga?$query", key = key)
                assertEquals(200, response.statusCode(), query)
                assertTrue(response.header("Cache-Control").contains("no-store"), query)
                val tree = response.tree()
                return tree.path("items").items().map { it.path("title").asString() } to tree.path("hasNextPage").asBoolean()
            }
            assertEquals(listOf("Empty", "Work") to false, titles("size=20"))
            assertEquals(listOf("Empty", "Work") to false, titles("downloaded=false&size=20"))
            assertEquals(listOf("Work") to false, titles("downloaded=true"))
            assertEquals(listOf("Work") to false, titles("downloaded=true&size=1"))
            assertEquals(emptyList<String>() to false, titles("downloaded=true&size=1&page=2"))
            assertEquals(listOf("Work") to false, titles("downloaded=true&q=wor"))
            assertEquals(emptyList<String>() to false, titles("downloaded=true&q=emp"))

            // Links are relative to the API base, so they keep the configured server and prefix.
            val details = app.call(apiBase.resolve(summary.path("url").asString()).toString(), key = key)
            assertEquals(200, details.statusCode())
            assertEquals("About Work", details.tree().path("description").asString())
            assertEquals(
                listOf("Action"),
                details
                    .tree()
                    .path("genres")
                    .items()
                    .map { it.asString() },
            )
            assertEquals("ongoing", details.tree().path("status").asString())
            val coverResponse = app.call(apiBase.resolve(details.tree().path("coverUrl").asString()).toString(), key = key)
            assertEquals(200, coverResponse.statusCode())
            assertEquals("image/png", coverResponse.header("Content-Type"))
            assertTrue(coverResponse.header("Cache-Control").contains("no-store"))
            assertArrayEquals(cover, coverResponse.body())
            assertEquals("COVER_NOT_FOUND", app.call("/api/reading/v1/manga/${empty.libraryId}/cover", key = key).code())
            assertEquals(
                emptyList<String>(),
                app
                    .call(
                        "/api/reading/v1/manga/${empty.libraryId}/chapters",
                        key = key,
                    ).tree()
                    .path("items")
                    .items()
                    .map { it.path("id").asString() },
            )
            assertEquals(404, app.call("/api/reading/v1/manga/lib-unknown", key = key).statusCode())
            assertEquals("MANGA_NOT_FOUND", app.call("/api/reading/v1/manga/lib-unknown/chapters", key = key).code())

            val chapters =
                app
                    .call(
                        apiBase.resolve(details.tree().path("chaptersUrl").asString()).toString(),
                        key = key,
                    ).tree()
                    .path("items")
            assertEquals(listOf("1", "2"), chapters.items().map { it.path("number").asString() })
            assertEquals(listOf(2, 2), chapters.items().map { it.path("pageCount").asInt() })
            val pagesUrl = apiBase.resolve(chapters.path(0).path("pagesUrl").asString()).toString()
            val pages = app.call(pagesUrl, key = key, headers = mapOf("Accept-Encoding" to "gzip, br"))
            assertEquals(200, pages.statusCode())
            // Chapter IDs derive from the chapter key; a link saved before the keys still names the chapter.
            assertTrue(
                chapters
                    .path(0)
                    .path("id")
                    .asString()
                    .startsWith("k"),
            )
            val legacy =
                "c" +
                    Base64
                        .getUrlEncoder()
                        .withoutPadding()
                        .encodeToString("${work.libraryId} ${ReadingLibraryFixture.SOURCE} manga ch1".toByteArray())
            val legacyPages = app.call("/api/reading/v1/chapters/$legacy/pages", key = key)
            assertEquals(200, legacyPages.statusCode())
            assertEquals(pages.tree().path("version").asString(), legacyPages.tree().path("version").asString())
            assertTrue(pages.header("Cache-Control").contains("no-store"))
            assertTrue(pages.headers().firstValue("Content-Encoding").isEmpty)
            assertEquals(
                listOf(30, 50),
                pages
                    .tree()
                    .path("pages")
                    .items()
                    .map { it.path("width").asInt() },
            )
            val imageUrl =
                apiBase
                    .resolve(
                        pages
                            .tree()
                            .path("pages")
                            .path(1)
                            .path("url")
                            .asString(),
                    ).toString()
            val image = app.call(imageUrl, key = key)
            assertEquals(200, image.statusCode())
            assertEquals("image/png", image.header("Content-Type"))
            assertEquals("nosniff", image.header("X-Content-Type-Options"))
            assertTrue(image.header("Cache-Control").contains("no-store"))
            assertArrayEquals(first[1], image.body())
            val (_, foreignKey) = app.key(admin, "Admin device")
            val workUrl = apiBase.resolve("manga/${work.libraryId}").toString()
            val coverUrl = apiBase.resolve(details.tree().path("coverUrl").asString()).toString()
            for (url in listOf(workUrl, coverUrl, "$workUrl/chapters", pagesUrl, imageUrl)) {
                assertEquals(404, app.call(url, key = foreignKey).statusCode(), url)
            }
            val (_, secondReadingKey) = app.key(reader, "Another reader")
            val keyRoute = "/api/me/reading-api-keys/$keyId"
            assertEquals(200, app.call(keyRoute, "PATCH", """{"scope":"reading","enabled":false}""", reader).statusCode())
            for (url in listOf("/api/reading/v1/manga", workUrl, coverUrl, "$workUrl/chapters", pagesUrl, imageUrl)) {
                val denied = app.call(url, key = key)
                assertEquals(401, denied.statusCode(), url)
                assertEquals("UNAUTHENTICATED", denied.code(), url)
                assertEquals(200, app.call(url, key = secondReadingKey).statusCode(), url)
            }
            assertEquals(200, app.call("/api/reading/v1/docs").statusCode())
            assertEquals(200, app.call("/api/reading/v1/openapi.json").statusCode())
            assertEquals(200, app.call(keyRoute, "PATCH", """{"scope":"reading","enabled":true}""", reader).statusCode())
            assertEquals(200, app.call(coverUrl, key = key).statusCode())
            assertEquals(200, app.call(imageUrl, key = key).statusCode())
            val personalEntry = "/api/me/library/entries/${work.libraryId}"
            assertEquals(204, app.call(personalEntry, "DELETE", cookie = reader).statusCode())
            for (url in listOf(workUrl, coverUrl, "$workUrl/chapters", pagesUrl, imageUrl)) {
                assertEquals(404, app.call(url, key = key).statusCode(), url)
            }
            assertEquals(
                204,
                app.call("/api/me/library/entries", "POST", """{"libraryIds":["${work.libraryId}"]}""", reader).statusCode(),
            )

            val cbzPages = app.call(apiBase.resolve(chapters.path(1).path("pagesUrl").asString()).toString(), key = key).tree()
            assertEquals(
                200,
                app
                    .call(
                        apiBase
                            .resolve(
                                cbzPages
                                    .path("pages")
                                    .path(0)
                                    .path("url")
                                    .asString(),
                            ).toString(),
                        key = key,
                    ).statusCode(),
            )

            // A client that leaves mid-transfer releases the file; the next request is served normally.
            val partial =
                http.send(
                    HttpRequest
                        .newBuilder(URI(imageUrl))
                        .header("X-API-Key", key)
                        .GET()
                        .build(),
                    HttpResponse.BodyHandlers.ofInputStream(),
                )
            partial.body().use { it.read() }
            assertEquals(200, app.call(imageUrl, key = key).statusCode())

            // A newer download keeps the chapter id; the saved image link is stale and the list is current.
            seed.complete("job-3", "ch1", cbz = false, seed = 9)
            val replaced = app.call(pagesUrl, key = key).tree()
            assertEquals(chapters.path(0).path("id").asString(), replaced.path("chapterId").asString())
            assertTrue(replaced.path("version").asString() != pages.tree().path("version").asString())
            val stale = app.call(imageUrl, key = key)
            assertEquals(410, stale.statusCode())
            assertEquals("STALE_PAGE", stale.code())
            assertEquals(
                200,
                app
                    .call(
                        apiBase
                            .resolve(
                                replaced
                                    .path("pages")
                                    .path(1)
                                    .path("url")
                                    .asString(),
                            ).toString(),
                        key = key,
                    ).statusCode(),
            )
            assertEquals("CHAPTER_NOT_FOUND", app.call("/api/reading/v1/chapters/cnotachapter/pages", key = key).code())
            assertEquals("PAGE_NOT_FOUND", app.call("$pagesUrl/garbage", key = key).code())

            // Reading through the API admitted no download and recorded no progress.
            assertEquals(jobs + 1, queue.jobs().size)
            val progress = app.get(ReadingProgressService::class.java)
            listOf("ch1", "ch2").forEach { assertNull(progress.chapter(readerId, ChapterIdentity("test.kotlin", "manga", it))) }

            // A revoked key stops even links already obtained; library removal refuses them even with files present.
            val currentImage =
                apiBase
                    .resolve(
                        replaced
                            .path("pages")
                            .path(0)
                            .path("url")
                            .asString(),
                    ).toString()
            val (_, second) = app.key(reader, "Tablet")
            assertEquals(204, app.call("/api/me/reading-api-keys/$keyId", "DELETE", cookie = reader).statusCode())
            assertEquals(401, app.call(currentImage, key = key).statusCode())
            assertEquals(401, app.call(apiBase.resolve(details.tree().path("coverUrl").asString()).toString(), key = key).statusCode())
            assertEquals(200, app.call(currentImage, key = second).statusCode())
            // Its downloaded chapters go with the work (the server's removal deletes them first); files remain here.
            val files = seed.output("job-3")
            seed.downloaded.all().forEach { seed.downloaded.delete(it.id, it.relativePath) }
            library.removeById(work.libraryId)
            assertTrue(Files.exists(files))
            assertEquals("CHAPTER_NOT_FOUND", app.call(currentImage, key = second).code())
            assertEquals("CHAPTER_NOT_FOUND", app.call(pagesUrl, key = second).code())
            assertEquals("MANGA_NOT_FOUND", app.call(apiBase.resolve(summary.path("url").asString()).toString(), key = second).code())
        }
    }
}
