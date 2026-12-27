package app.mangahappiness.server.routes.account

import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.server.http.session
import app.mangahappiness.server.routes.reader.readerRoutes
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.net.http.WebSocketHandshakeException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Timeout(180)
class AccountApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()
    private val secrets = mutableSetOf<String>()

    private fun start(): TestServer = TestServer.start(directory, properties = mapOf("manga.events-session-check-seconds" to "1"))

    private fun TestServer.call(
        path: String,
        method: String = "GET",
        body: String? = null,
        cookie: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI(base + path)).timeout(Duration.ofSeconds(60))
        if (body != null) builder.header("Content-Type", "application/json")
        if (cookie != null) builder.header("Cookie", cookie)
        headers.forEach(builder::header)
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString()).also { response ->
            secrets.forEach { assertFalse(response.body().contains(it), "$path exposed a password or token") }
        }
    }

    private fun HttpResponse<String>.tree(): JsonNode = TestJson.readTree(body())

    private fun HttpResponse<String>.code(): String = tree().path("code").asString()

    private fun credentials(
        username: String,
        password: String,
    ) = """{"username":"$username","password":"$password"}""".also { secrets += password }

    private fun TestServer.signIn(
        username: String,
        password: String,
    ): String {
        val response = call("/api/auth/login", "POST", credentials(username, password))
        assertEquals(200, response.statusCode(), response.body())
        return TestSessions.sessionCookie(response).also { secrets += it.substringAfter('=') }
    }

    @Test
    fun `personal collections and categories are isolated and bulk additions are atomic`() {
        lateinit var readerId: String
        lateinit var id: String
        start().use { app ->
            val admin = TestSessions.cookie(app)
            readerId = app.createUser(admin, "leitor", "reader")
            app.createUser(admin, "outra", "reader")
            val reader = app.signIn("leitor", "leitor-password")
            val other = app.signIn("outra", "outra-password")
            val fixture = ReadingLibraryFixture(app, directory.resolve("downloads"))
            fixture.install()
            id = fixture.library.add(fixture.snapshot("Work", "work", emptyList())).libraryId
            val path = "/api/me/library"

            assertEquals(403, app.call("/api/library", cookie = reader).statusCode())
            assertEquals(200, app.call("/api/library/entries/$id", cookie = reader).statusCode())
            assertEquals(
                false,
                app
                    .call("$path/preferences", cookie = reader)
                    .tree()
                    .path("autoAdd")
                    .asBoolean(),
            )
            assertEquals(
                "LIBRARY_NOT_FOUND",
                app.call("$path/entries", "POST", """{"libraryIds":["$id","missing"]}""", reader).code(),
            )
            assertEquals(0, app.call(path, cookie = reader).tree().size())
            repeat(2) {
                assertEquals(204, app.call("$path/entries", "POST", """{"libraryIds":["$id","$id"]}""", reader).statusCode())
            }
            assertEquals(1, app.call(path, cookie = reader).tree().size())
            assertEquals(0, app.call("$path?userId=$readerId", cookie = other).tree().size())
            val category =
                app
                    .call("/api/me/categories", "POST", """{"name":"Lendo"}""", reader)
                    .tree()
                    .path("id")
                    .asString()
            val foreign =
                app
                    .call("/api/me/categories", "POST", """{"name":"Lendo"}""", other)
                    .tree()
                    .path("id")
                    .asString()
            assertTrue(category.isNotBlank())
            assertTrue(foreign.isNotBlank())
            assertEquals(
                "CATEGORY_NAME_TAKEN",
                app.call("/api/me/categories", "POST", """{"name":"lendo"}""", reader).code(),
            )
            assertEquals("CATEGORY_NOT_FOUND", app.call("/api/me/categories/$category", "DELETE", cookie = other).code())
            val assignment = "$path/entries/$id/categories"
            assertEquals("CATEGORY_NOT_FOUND", app.call(assignment, "PUT", """{"categoryIds":["$foreign"]}""", reader).code())
            assertEquals(200, app.call(assignment, "PUT", """{"categoryIds":["$category"]}""", reader).statusCode())
            assertEquals(200, app.call("$path/preferences", "PUT", """{"autoAdd":true}""", reader).statusCode())
        }
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val reader = app.signIn("leitor", "leitor-password")
            assertEquals(1, app.call("/api/me/library", cookie = reader).tree().size())
            assertEquals(
                true,
                app
                    .call("/api/me/library/preferences", cookie = reader)
                    .tree()
                    .path("autoAdd")
                    .asBoolean(),
            )
            assertEquals(204, app.call("/api/users/$readerId", "DELETE", cookie = admin).statusCode())
            val replacement = app.createUser(admin, "leitor", "reader")
            assertTrue(replacement != readerId)
            val renewed = app.signIn("leitor", "leitor-password")
            assertEquals(0, app.call("/api/me/library", cookie = renewed).tree().size())
            assertEquals(0, app.call("/api/me/categories", cookie = renewed).tree().size())
            assertEquals(
                false,
                app
                    .call("/api/me/library/preferences", cookie = renewed)
                    .tree()
                    .path("autoAdd")
                    .asBoolean(),
            )
            assertEquals(200, app.call("/api/library/entries/$id", cookie = renewed).statusCode())
        }
    }

    @Test
    fun `new admissions auto-add once and server removal deletes downloads and local progress`() {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val readerId = app.createUser(admin, "leitor", "reader")
            val otherId = app.createUser(admin, "outra", "reader")
            val reader = app.signIn("leitor", "leitor-password")
            val other = app.signIn("outra", "outra-password")
            val downloads = Files.createDirectories(directory.resolve("downloads")).toRealPath()
            val fixture = ReadingLibraryFixture(app, downloads)
            fixture.install()
            val prior = fixture.library.add(fixture.snapshot("Existing", "old", emptyList()))
            val path = "/api/me/library"
            assertEquals(200, app.call("$path/preferences", "PUT", """{"autoAdd":true}""", reader).statusCode())
            assertEquals(0, app.call(path, cookie = reader).tree().size())
            fixture.library.migrate(
                prior.libraryId,
                prior.bindingRevision,
                fixture.snapshot("Migrated", "migrated", emptyList()),
                ReadingLibraryFixture.REVISION,
            )
            assertEquals(0, app.call(path, cookie = reader).tree().size())

            val snapshot = fixture.snapshot("New work", "manga", listOf("c1" to "1"))
            val first =
                java.util.concurrent.CompletableFuture
                    .supplyAsync { fixture.library.add(snapshot) }
            val second =
                java.util.concurrent.CompletableFuture
                    .supplyAsync { fixture.library.add(snapshot) }
            val id = first.join().libraryId
            assertEquals(id, second.join().libraryId)
            assertEquals(
                id,
                app
                    .call(path, cookie = reader)
                    .tree()
                    .single()
                    .path("libraryId")
                    .asString(),
            )
            assertEquals(0, app.call(path, cookie = other).tree().size())

            val category =
                app
                    .call("/api/me/categories", "POST", """{"name":"Lendo"}""", reader)
                    .tree()
                    .path("id")
                    .asString()
            val assignment = "$path/entries/$id/categories"
            assertEquals(200, app.call(assignment, "PUT", """{"categoryIds":["$category"]}""", reader).statusCode())
            fixture.complete("personal-removal", "c1", cbz = true)
            val output = fixture.output("personal-removal")
            fixture.submit("active-removal", "c2")
            fixture.complete("unrelated", "c1", cbz = false, mangaId = "migrated")
            val unrelated = fixture.output("unrelated")
            val source = ReadingLibraryFixture.SOURCE
            assertEquals(
                200,
                app
                    .call(
                        "/api/me/reading-progress/state",
                        "PUT",
                        """{"sourceId":"$source","mangaId":"manga","chapterId":"c1","read":true}""",
                        reader,
                    ).statusCode(),
            )
            val progress = app.get(ReadingProgressStore::class.java)
            val chapter = ChapterIdentity(source, "manga", "c1")
            val otherChapter = ChapterIdentity(source, "migrated", "c1")
            progress.markRead(otherId, listOf(chapter, otherChapter))
            assertEquals("read", progress.chapter(readerId, chapter)?.state?.wire)
            assertEquals("read", progress.chapter(otherId, chapter)?.state?.wire)
            val removal = "/api/library/entries/$id"
            assertEquals(204, app.call(removal, "DELETE", cookie = admin).statusCode())
            assertEquals(204, app.call(removal, "DELETE", cookie = admin).statusCode())
            // The downloaded chapters went with the work; their outputs leave with the next removal pass.
            assertEquals(null, fixture.downloaded.downloaded("personal-removal"))
            app.components.downloads.outputRemovals
                .run()
            assertEquals(0, app.call(path, cookie = reader).tree().size())
            assertEquals(1, app.call("/api/me/categories", cookie = reader).tree().size())
            assertFalse(Files.exists(output))
            assertTrue(Files.exists(unrelated))
            assertEquals(null, fixture.queue.job("personal-removal"))
            assertEquals(null, fixture.queue.job("active-removal"))
            assertEquals(null, progress.chapter(readerId, chapter))
            assertEquals(null, progress.chapter(otherId, chapter))
            assertEquals("read", progress.chapter(otherId, otherChapter)?.state?.wire)
        }
    }

    @Test
    fun `readers can select eligible works while server management requires curator`() {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            app.createUser(admin, "leitor", "reader")
            app.createUser(admin, "curador", "curator")
            val reader = app.signIn("leitor", "leitor-password")
            val curator = app.signIn("curador", "curador-password")
            val eligible = "/api/me/library/eligible"
            assertTrue(
                app
                    .call(eligible, cookie = reader)
                    .tree()
                    .path("serverEmpty")
                    .asBoolean(),
            )
            val fixture = ReadingLibraryFixture(app, directory.resolve("downloads"))
            fixture.install()
            val entry = fixture.library.add(fixture.snapshot("Álbum A", "a", emptyList()))
            val a = entry.libraryId
            val cover = ReadingLibraryFixture.png(8, 8)
            val stored = checkNotNull(app.get(LibraryCoverStore::class.java).save(a, entry.bindingRevision, "image/png", cover, null))
            val b = fixture.library.add(fixture.snapshot("Album B", "b", listOf("b1" to "1"))).libraryId
            val category =
                app
                    .call("/api/categories", "POST", """{"name":"Weekly"}""", curator)
                    .tree()
                    .path("id")
                    .asString()
            val assign = "/api/library/entries/$a/categories"
            assertEquals(200, app.call(assign, "PUT", """{"categoryIds":["$category"]}""", curator).statusCode())
            assertEquals(
                category,
                app
                    .call("/api/categories", cookie = reader)
                    .tree()
                    .single()
                    .path("id")
                    .asString(),
            )
            val first = app.call("$eligible?q=album&size=1", cookie = reader).tree()
            val source = ReadingLibraryFixture.SOURCE
            assertEquals(
                200,
                app
                    .call(
                        "/api/me/reading-progress/state",
                        "PUT",
                        """{"sourceId":"$source","mangaId":"b","chapterId":"b1","read":true}""",
                        reader,
                    ).statusCode(),
            )
            val eligibleCompleted = app.call("$eligible?q=album&size=1&statuses=completed", cookie = reader).tree()
            assertEquals(
                b,
                eligibleCompleted
                    .path("items")
                    .single()
                    .path("libraryId")
                    .asString(),
            )
            assertEquals(1, eligibleCompleted.path("total").asInt())
            assertEquals(
                b,
                app
                    .call("/api/library?q=album&size=1&statuses=unread&categories=UNCATEGORIZED", cookie = curator)
                    .tree()
                    .path("items")
                    .single()
                    .path("libraryId")
                    .asString(),
            )
            assertEquals(
                a,
                first
                    .path("items")
                    .single()
                    .path("libraryId")
                    .asString(),
            )
            assertTrue(first.path("hasMore").asBoolean())
            assertFalse(first.path("serverEmpty").asBoolean())
            assertEquals(
                "/api/library/entries/$a/cover?v=${stored.version}",
                first
                    .path("items")
                    .single()
                    .path("coverUrl")
                    .asString(),
            )
            val second = app.call("$eligible?q=album&size=1&page=2", cookie = reader).tree()
            assertEquals(
                b,
                second
                    .path("items")
                    .single()
                    .path("libraryId")
                    .asString(),
            )
            assertFalse(second.path("hasMore").asBoolean())
            assertTrue(
                second
                    .path("items")
                    .single()
                    .path("coverUrl")
                    .isNull,
            )
            assertEquals(
                b,
                app
                    .call("$eligible?categories=UNCATEGORIZED", cookie = reader)
                    .tree()
                    .path("items")
                    .single()
                    .path("libraryId")
                    .asString(),
            )
            assertEquals(200, app.call("/api/library/entries/$a", cookie = reader).statusCode())
            assertEquals(403, app.call("/api/library", cookie = reader).statusCode())
            assertEquals(403, app.call(assign, "PUT", """{"categoryIds":[]}""", reader).statusCode())
            val impact = "/api/library/entries/$a/affected-accounts"
            assertEquals(403, app.call(impact, cookie = reader).statusCode())
            for (path in listOf("/my-library", "/my-categories", "/server-library", "/server-categories")) {
                assertEquals(200, app.call(path, cookie = reader).statusCode(), path)
            }
            assertEquals(204, app.call("/api/me/library/entries", "POST", """{"libraryIds":["$a"]}""", reader).statusCode())
            assertEquals(
                1,
                app
                    .call(impact, cookie = curator)
                    .tree()
                    .path("count")
                    .asInt(),
            )
            assertEquals(
                0,
                app
                    .call("$eligible?categories=$category", cookie = reader)
                    .tree()
                    .path("items")
                    .size(),
            )
            assertEquals(204, app.call("/api/me/library/entries", "POST", """{"libraryIds":["$b"]}""", reader).statusCode())
            val allSaved = app.call(eligible, cookie = reader).tree()
            assertEquals(0, allSaved.path("items").size())
            assertFalse(allSaved.path("serverEmpty").asBoolean())

            val serverLibrary = "/api/library"
            val personalLibrary = "/api/me/library"
            for ((path, cookie) in listOf(serverLibrary to curator, personalLibrary to reader)) {
                val firstPage = app.call("$path?q=album&categories=&page=1&size=1", cookie = cookie).tree()
                assertEquals(
                    a,
                    firstPage
                        .path("items")
                        .single()
                        .path("libraryId")
                        .asString(),
                )
                assertTrue(firstPage.path("hasMore").asBoolean())
                assertFalse(firstPage.path("libraryEmpty").asBoolean())
                val secondPage = app.call("$path?q=album&categories=&page=2&size=1", cookie = cookie).tree()
                assertEquals(
                    b,
                    secondPage
                        .path("items")
                        .single()
                        .path("libraryId")
                        .asString(),
                )
                assertFalse(secondPage.path("hasMore").asBoolean())
                assertEquals(400, app.call("$path?page=0", cookie = cookie).statusCode())
                val uncategorized = app.call("$path?categories=UNCATEGORIZED", cookie = cookie).tree()
                assertEquals(
                    b,
                    uncategorized
                        .path("items")
                        .single()
                        .path("libraryId")
                        .asString(),
                )
            }
            val categoryAssignment =
                app
                    .call("/api/me/categories", "POST", """{"name":"Reading"}""", reader)
                    .tree()
                    .path("id")
                    .asString()
            val personalAssignment = "$personalLibrary/entries/$b/categories"
            assertEquals(200, app.call(personalAssignment, "PUT", """{"categoryIds":["$categoryAssignment"]}""", reader).statusCode())
            val combined =
                app
                    .call(
                        "$personalLibrary?q=album&categories=$category&personalCategories=UNCATEGORIZED",
                        cookie = reader,
                    ).tree()
            assertEquals(
                a,
                combined
                    .path("items")
                    .single()
                    .path("libraryId")
                    .asString(),
            )
            val noMatches = app.call("$personalLibrary?categories=$category&personalCategories=$categoryAssignment", cookie = reader).tree()
            assertEquals(0, noMatches.path("items").size())
            assertFalse(noMatches.path("libraryEmpty").asBoolean())
            assertTrue(
                app
                    .call("$personalLibrary?page=1", cookie = curator)
                    .tree()
                    .path("libraryEmpty")
                    .asBoolean(),
            )
            assertEquals(403, app.call("$serverLibrary?page=1", cookie = reader).statusCode())
        }
    }

    private fun TestServer.createUser(
        admin: String,
        username: String,
        role: String,
    ): String {
        secrets += "$username-password"
        val created =
            call(
                "/api/users",
                "POST",
                """{"username":"$username","password":"$username-password","role":"$role"}""",
                admin,
            )
        assertEquals(200, created.statusCode(), created.body())
        assertEquals(role, created.tree().path("role").asString())
        return created.tree().path("id").asString()
    }

    @Test
    fun `setup, sign-in cookies, sign-out and typed errors`() {
        start().use { app ->
            assertEquals(200, app.call("/api/health").statusCode())
            assertEquals(
                true,
                app
                    .call("/api/setup")
                    .tree()
                    .path("required")
                    .asBoolean(),
            )
            listOf("/api/library", "/api/me", "/api/settings", "/api/events").forEach {
                val blocked = app.call(it)
                assertEquals(409, blocked.statusCode(), it)
                assertEquals("SETUP_REQUIRED", blocked.code())
            }
            assertEquals("INVALID_PASSWORD", app.call("/api/setup", "POST", credentials("Ana", "12345")).code())
            assertEquals("INVALID_USERNAME", app.call("/api/setup", "POST", credentials("a b", "123456")).code())
            assertEquals(
                true,
                app
                    .call("/api/setup")
                    .tree()
                    .path("required")
                    .asBoolean(),
            )

            val setup = app.call("/api/setup", "POST", credentials("Ana", "123456"))
            assertEquals(200, setup.statusCode())
            assertTrue(
                setup
                    .headers()
                    .firstValue("Cache-Control")
                    .orElse("")
                    .contains("no-store"),
            )
            assertEquals(setOf("id", "username", "role"), setup.tree().propertyNames().toSet())
            assertEquals("admin", setup.tree().path("role").asString())
            val cookieHeader = setup.headers().allValues("Set-Cookie").single { it.startsWith("manga_session=") }
            listOf("HttpOnly", "SameSite=Strict", "Path=/", "Max-Age=").forEach { assertTrue(cookieHeader.contains(it), cookieHeader) }
            assertFalse(cookieHeader.contains("Secure"))
            val admin = TestSessions.sessionCookie(setup).also { secrets += it.substringAfter('=') }
            assertFalse(setup.body().contains(admin.substringAfter('=')))

            assertEquals("SETUP_ALREADY_COMPLETED", app.call("/api/setup", "POST", credentials("Bia", "123456")).code())
            assertEquals(
                false,
                app
                    .call("/api/setup")
                    .tree()
                    .path("required")
                    .asBoolean(),
            )
            assertEquals(
                "Ana",
                app
                    .call("/api/me", cookie = admin)
                    .tree()
                    .path("username")
                    .asString(),
            )
            assertTrue(
                app
                    .call("/api/me", cookie = admin)
                    .headers()
                    .firstValue("Cache-Control")
                    .orElse("")
                    .contains("no-store"),
            )

            val anonymous = app.call("/api/library")
            assertEquals(401, anonymous.statusCode())
            assertEquals("UNAUTHENTICATED", anonymous.code())
            val forged = app.call("/api/library", cookie = "manga_session=${"x".repeat(43)}")
            assertEquals(401, forged.statusCode())
            assertTrue(forged.headers().allValues("Set-Cookie").any { it.startsWith("manga_session=;") && it.contains("Max-Age=0") })
            assertEquals(200, app.call("/api/library", cookie = admin).statusCode())

            listOf("ana" to "wrong-password", "nobody" to "123456").forEach { (name, password) ->
                val wrong = app.call("/api/auth/login", "POST", credentials(name, password))
                assertEquals(401, wrong.statusCode())
                assertEquals("INVALID_CREDENTIALS", wrong.code())
                assertTrue(wrong.headers().allValues("Set-Cookie").isEmpty())
            }
            val second = app.signIn("ANA", "123456")
            assertNotEquals(admin, second)
            val crossOrigin = app.call("/api/auth/logout", "POST", cookie = second, headers = mapOf("Origin" to "http://evil.example"))
            assertEquals(403, crossOrigin.statusCode())
            assertEquals(200, app.call("/api/me", cookie = second).statusCode())
            val logout = app.call("/api/auth/logout", "POST", cookie = second, headers = mapOf("Origin" to app.base))
            assertEquals(204, logout.statusCode())
            assertTrue(logout.headers().allValues("Set-Cookie").any { it.startsWith("manga_session=;") && it.contains("Max-Age=0") })
            assertEquals(401, app.call("/api/me", cookie = second).statusCode())
            assertEquals(200, app.call("/api/me", cookie = admin).statusCode())

            assertEquals(404, app.call("/api/settings/language", cookie = admin).statusCode())
            listOf("/login", "/setup", "/account", "/users", "/preferences", "/read/toon/42/c1", "/search/toon/42").forEach {
                val page = app.call(it)
                assertEquals(200, page.statusCode(), it)
                assertTrue(page.body().contains("<title>SPA</title>"), it)
            }
        }
    }

    @Test
    fun `roles grant their areas and changes apply to the next request`() {
        start().use { app ->
            val admin = TestSessions.signIn("${app.base}/api", "/setup", "Ana", "123456").also { secrets += it.substringAfter('=') }
            secrets += "123456"
            val readerId = app.createUser(admin, "leitor", "reader")
            val curatorId = app.createUser(admin, "curadora", "curator")
            assertEquals(
                "USERNAME_TAKEN",
                app.call("/api/users", "POST", """{"username":"LEITOR","password":"123456","role":"reader"}""", admin).code(),
            )
            val reader = app.signIn("Leitor", "leitor-password")
            val curator = app.signIn("curadora", "curadora-password")

            // One route of every area of the policy: reader, curator and administrator areas.
            val readerRoutes =
                listOf(
                    "GET" to "/api/me/library",
                    "GET" to "/api/me",
                    "GET" to "/api/me/language",
                    "GET" to "/api/runtime/compatibility",
                    "GET" to "/api/sources",
                    "GET" to "/api/reader/chapters?sourceId=a&mangaId=b&chapterId=c",
                    "GET" to "/api/me/reader-preferences",
                )
            val curatorRoutes =
                listOf(
                    "POST" to "/api/catalog/unknown/search",
                    "POST" to "/api/catalog/unknown/work/details",
                    "GET" to "/api/catalog/unknown/work/cover",
                    "GET" to "/api/sources/unknown/filters",
                    "GET" to "/api/library",
                    "DELETE" to "/api/library/entries/unknown",
                    "GET" to "/api/downloads",
                    "POST" to "/api/interventions/unknown/access",
                    "GET" to "/api/source-installations",
                    "GET" to "/api/sources/unknown/preferences",
                    "GET" to "/api/runtime",
                )
            val adminRoutes =
                listOf(
                    "GET" to "/api/settings",
                    "GET" to "/api/settings/catalog-cache",
                    "PUT" to "/api/sources/unknown/preferences",
                    "GET" to "/api/source-repositories",
                    "POST" to "/api/source-installations",
                    "POST" to "/api/source-installations/test.source/reinstall",
                    "GET" to "/api/storage",
                    "GET" to "/api/users",
                )

            fun status(
                cookie: String,
                route: Pair<String, String>,
            ) = app
                .call(
                    route.second,
                    route.first,
                    if (route.first == "GET" ||
                        route.first == "DELETE"
                    ) {
                        null
                    } else {
                        "{}"
                    },
                    cookie,
                ).statusCode()
            readerRoutes.forEach { route -> listOf(reader, curator, admin).forEach { assertNotEquals(403, status(it, route), "$route") } }
            curatorRoutes.forEach { route ->
                val refused = app.call(route.second, route.first, if (route.first == "POST") "{}" else null, reader)
                assertEquals(403, refused.statusCode(), "$route")
                assertEquals("FORBIDDEN", refused.code())
                listOf(curator, admin).forEach { assertTrue(status(it, route) !in setOf(401, 403), "$route") }
            }
            adminRoutes.forEach { route ->
                listOf(reader, curator).forEach { assertEquals(403, status(it, route), "$route") }
                assertTrue(status(admin, route) !in setOf(401, 403), "$route")
            }

            assertEquals(
                "auto",
                app
                    .call("/api/me/language", cookie = reader)
                    .tree()
                    .path("language")
                    .asString(),
            )
            assertEquals(200, app.call("/api/me/language", "PUT", """{"language":"en-us"}""", reader).statusCode())
            assertEquals(400, app.call("/api/me/language", "PUT", """{"language":"es-es"}""", reader).statusCode())
            assertEquals(
                "en-us",
                app
                    .call("/api/me/language", cookie = reader)
                    .tree()
                    .path("language")
                    .asString(),
            )
            assertEquals(
                "auto",
                app
                    .call("/api/me/language", cookie = curator)
                    .tree()
                    .path("language")
                    .asString(),
            )

            assertEquals(200, app.call("/api/downloads", cookie = curator).statusCode())
            assertEquals(
                "reader",
                app
                    .call("/api/users/$curatorId", "PUT", """{"role":"reader"}""", admin)
                    .tree()
                    .path("role")
                    .asString(),
            )
            assertEquals(403, app.call("/api/downloads", cookie = curator).statusCode())
            assertEquals(
                "reader",
                app
                    .call("/api/me", cookie = curator)
                    .tree()
                    .path("role")
                    .asString(),
            )

            val adminId =
                app
                    .call("/api/me", cookie = admin)
                    .tree()
                    .path("id")
                    .asString()
            val last = app.call("/api/users/$adminId", "PUT", """{"role":"curator"}""", admin)
            assertEquals(409, last.statusCode())
            assertEquals("LAST_ADMINISTRATOR", last.code())
            assertEquals("LAST_ADMINISTRATOR", app.call("/api/users/$adminId", "DELETE", cookie = admin).code())
            assertEquals(
                "admin",
                app
                    .call("/api/me", cookie = admin)
                    .tree()
                    .path("role")
                    .asString(),
            )

            assertEquals(
                true,
                app
                    .call("/api/users/$readerId", "PUT", """{"disabled":true}""", admin)
                    .tree()
                    .path("disabled")
                    .asBoolean(),
            )
            assertEquals(401, app.call("/api/library", cookie = reader).statusCode())
            assertEquals("INVALID_CREDENTIALS", app.call("/api/auth/login", "POST", credentials("leitor", "leitor-password")).code())
            app.call("/api/users/$readerId", "PUT", """{"disabled":false}""", admin)
            val again = app.signIn("leitor", "leitor-password")

            secrets += "nova-senha"
            assertEquals(204, app.call("/api/users/$readerId/password", "POST", """{"password":"nova-senha"}""", admin).statusCode())
            assertEquals(401, app.call("/api/library", cookie = again).statusCode())
            val renewed = app.signIn("leitor", "nova-senha")
            val other = app.signIn("leitor", "nova-senha")
            val wrongCurrent = app.call("/api/me/password", "PUT", """{"currentPassword":"wrong!","newPassword":"terceira"}""", renewed)
            assertEquals("CURRENT_PASSWORD_INVALID", wrongCurrent.code())
            secrets += "terceira"
            assertEquals(
                204,
                app.call("/api/me/password", "PUT", """{"currentPassword":"nova-senha","newPassword":"terceira"}""", renewed).statusCode(),
            )
            assertEquals(200, app.call("/api/me", cookie = renewed).statusCode())
            assertEquals(401, app.call("/api/me", cookie = other).statusCode())

            val users = app.call("/api/users", cookie = admin)
            assertEquals(
                listOf("Ana", "leitor", "curadora"),
                users
                    .tree()
                    .iterator()
                    .asSequence()
                    .map { it.path("username").asString() }
                    .toList(),
            )
            assertTrue(
                users.tree().iterator().asSequence().all {
                    it.propertyNames().toSet() ==
                        setOf("id", "username", "role", "disabled", "createdAt", "secondFactor")
                },
            )
            assertEquals(204, app.call("/api/users/$readerId", "DELETE", cookie = admin).statusCode())
            assertEquals(401, app.call("/api/me", cookie = renewed).statusCode())
            assertEquals("USER_NOT_FOUND", app.call("/api/users/$readerId", "DELETE", cookie = admin).code())
        }
    }

    @Test
    fun `the desktop WebSocket and the event stream follow the session and role`() {
        start().use { app ->
            val admin = TestSessions.signIn("${app.base}/api", "/setup", "Ana", "123456")
            val readerId = app.createUser(admin, "leitor", "reader")
            app.createUser(admin, "curadora", "curator")
            val reader = app.signIn("leitor", "leitor-password")
            val curator = app.signIn("curadora", "curadora-password")

            val desktop = URI(app.base.replace("http", "ws") + "/api/interventions/unknown/desktop?ticket=${"a".repeat(48)}")

            fun handshake(cookie: String?): Int? {
                val builder = http.newWebSocketBuilder()
                if (cookie != null) builder.header("Cookie", cookie)
                val closed = CompletableFuture<Int>()
                return try {
                    builder
                        .buildAsync(
                            desktop,
                            object : WebSocket.Listener {
                                override fun onClose(
                                    webSocket: WebSocket,
                                    statusCode: Int,
                                    reason: String,
                                ): CompletionStage<*>? {
                                    closed.complete(statusCode)
                                    return null
                                }
                            },
                        ).get(30, TimeUnit.SECONDS)
                    closed.get(30, TimeUnit.SECONDS)
                    null
                } catch (failure: ExecutionException) {
                    (failure.cause as WebSocketHandshakeException).response.statusCode()
                }
            }
            assertEquals(401, handshake(null))
            assertEquals(403, handshake(reader))
            // A curator passes the session check; the missing intervention access still closes it.
            assertEquals(null, handshake(curator))

            fun stream(cookie: String) =
                http
                    .send(
                        HttpRequest
                            .newBuilder(URI(app.base + "/api/events"))
                            .header("Cookie", cookie)
                            .GET()
                            .build(),
                        HttpResponse.BodyHandlers.ofLines(),
                    ).also { assertEquals(200, it.statusCode()) }
                    .body()
            val curatorLines = stream(curator).iterator()
            assertTrue(generateSequence { curatorLines.next() }.take(20).any { it == "event:snapshot" })

            val pool = Executors.newSingleThreadExecutor()
            try {
                val readerEvents = pool.submit<List<String>> { stream(reader).toList() }
                Thread.sleep(1500)
                app.call("/api/settings", "PUT", app.call("/api/settings", cookie = admin).body(), admin)
                Thread.sleep(1500)
                app.call("/api/users/$readerId", "PUT", """{"disabled":true}""", admin)
                val lines = readerEvents.get(30, TimeUnit.SECONDS)
                assertFalse(lines.any { it == "event:snapshot" || it == "event:source-management" }, lines.toString())
                assertTrue(lines.contains("event:session"), lines.toString())
            } finally {
                pool.shutdownNow()
            }
            assertEquals(401, app.call("/api/events", cookie = reader).statusCode())
        }
    }

    @Test
    fun `repeated failed sign-ins are throttled even with the right password`() {
        start().use { app ->
            TestSessions.signIn("${app.base}/api", "/setup", "Ana", "123456")
            repeat(5) { assertEquals("INVALID_CREDENTIALS", app.call("/api/auth/login", "POST", credentials("ana", "wrong-$it")).code()) }
            val throttled = app.call("/api/auth/login", "POST", credentials("ana", "123456"))
            assertEquals(429, throttled.statusCode())
            assertEquals("TOO_MANY_ATTEMPTS", throttled.code())
            assertTrue(throttled.tree().path("retryAfterSeconds").asLong() >= 1)
            assertTrue(throttled.headers().firstValue("Retry-After").isPresent)
            Thread.sleep(1100)
            assertEquals(200, app.call("/api/auth/login", "POST", credentials("ana", "123456")).statusCode())
        }
    }
}
