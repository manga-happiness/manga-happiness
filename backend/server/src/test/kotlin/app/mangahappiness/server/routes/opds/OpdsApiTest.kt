package app.mangahappiness.server.routes.opds

import app.mangahappiness.application.services.ReadingProgressService
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.ReadingState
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
import org.junit.jupiter.api.io.TempDir
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.time.Duration
import java.util.Base64
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** The OPDS 1.2 catalog with OPDS-PSE: Basic authentication by key, feeds, page stream, progress and CBZ files. */
class OpdsApiTest {
    @TempDir lateinit var directory: Path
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

    private fun TestServer.send(
        path: String,
        method: String = "GET",
        body: String? = null,
        cookie: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path")).timeout(Duration.ofSeconds(60))
        if (body != null) builder.header("Content-Type", "application/json")
        if (cookie != null) builder.header("Cookie", cookie)
        headers.forEach(builder::header)
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray()).also { response ->
            val text = String(response.body())
            secrets.forEach { assertFalse(text.contains(it), "$path exposed a secret") }
        }
    }

    private fun TestServer.opds(
        path: String,
        key: String,
        user: String = "opds",
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<ByteArray> = send(path, method, headers = headers + ("Authorization" to basic(user, key)))

    private fun basic(
        user: String,
        password: String,
    ) = "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray())

    private fun TestServer.user(
        admin: String,
        name: String,
        role: String,
    ): Pair<String, String> {
        val created = send("/api/users", "POST", """{"username":"$name","password":"$name-password","role":"$role"}""", admin)
        assertEquals(200, created.statusCode(), String(created.body()))
        val id = TestJson.readTree(String(created.body())).path("id").asString()
        return id to TestSessions.signIn("http://127.0.0.1:$port/api", "/auth/login", name, "$name-password")
    }

    private fun TestServer.key(
        cookie: String,
        scopes: String,
    ): Pair<String, String> {
        val created = send("/api/me/reading-api-keys", "POST", """{"name":"Device","scopes":$scopes}""", cookie)
        assertEquals(201, created.statusCode(), String(created.body()))
        val tree = TestJson.readTree(String(created.body()))
        return tree.path("key").path("id").asString() to tree.path("secret").asString().also { secrets += it }
    }

    private fun HttpResponse<ByteArray>.header(name: String) = headers().firstValue(name).orElse("")

    private fun HttpResponse<ByteArray>.xml(): Document =
        DocumentBuilderFactory
            .newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(ByteArrayInputStream(body()))

    private fun Document.entries(): List<Element> = elements(documentElement, "entry")

    private fun elements(
        parent: Element,
        name: String,
    ): List<Element> {
        val nodes = parent.getElementsByTagNameNS(ATOM, name)
        return (0 until nodes.length).map { nodes.item(it) as Element }.filter { it.parentNode == parent }
    }

    private fun Element.title(): String = elements(this, "title").single().textContent

    private fun Element.link(rel: String): Element? = elements(this, "link").firstOrNull { it.getAttribute("rel") == rel }

    private fun Element.href(rel: String): String = checkNotNull(link(rel)) { "no $rel link" }.getAttribute("href")

    @Test
    fun `OPDS authenticates only the user opds with a key that has the OPDS scope`() {
        start().use { app ->
            val admin = TestSessions.signIn("http://127.0.0.1:${app.port}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val (_, reader) = app.user(admin, "leitor", "reader")
            val (_, curator) = app.user(admin, "curadora", "curator")
            val (_, opds) = app.key(reader, """["opds"]""")
            val (_, reading) = app.key(reader, """["reading"]""")

            val anonymous = app.send("/api/opds/v1.2")
            assertEquals(401, anonymous.statusCode())
            assertTrue(anonymous.header("WWW-Authenticate").startsWith("Basic realm="))
            assertEquals(401, app.opds("/api/opds/v1.2", opds, user = "ana").statusCode())
            assertEquals(401, app.opds("/api/opds/v1.2", reading).statusCode())
            val session = app.send("/api/opds/v1.2", cookie = reader)
            assertEquals(401, session.statusCode())
            assertTrue(session.header("WWW-Authenticate").startsWith("Basic"))
            assertTrue(session.headers().allValues("Set-Cookie").isEmpty(), "the session cookie is never renewed or cleared")
            assertEquals(401, app.send("/api/opds/v1.2", headers = mapOf("X-API-Key" to opds)).statusCode())
            // An OPDS key never reaches the reading API.
            assertEquals(401, app.send("/api/reading/v1/manga", headers = mapOf("X-API-Key" to opds)).statusCode())

            val root = app.opds("/api/opds/v1.2", opds)
            assertEquals(200, root.statusCode(), String(root.body()))
            assertTrue(root.header("Content-Type").startsWith("application/atom+xml;profile=opds-catalog;kind=navigation"))
            assertTrue(root.header("Cache-Control").contains("no-store"))
            val feed = root.xml()
            assertEquals(4, feed.entries().size)
            assertEquals("application/opensearchdescription+xml", feed.documentElement.link("search")?.getAttribute("type"))
            assertEquals(PSE, feed.documentElement.lookupNamespaceURI("pse"))

            // "Permitir OPDS": administrators only, and off answers 404 before any credential.
            assertEquals(403, app.send("/api/settings/opds", "PUT", """{"allowed":false}""", curator).statusCode())
            assertEquals(200, app.send("/api/settings/opds", "PUT", """{"allowed":false}""", admin).statusCode())
            val forbidden = app.opds("/api/opds/v1.2", opds)
            assertEquals(404, forbidden.statusCode())
            assertEquals("", forbidden.header("WWW-Authenticate"))
            assertEquals(404, app.send("/api/opds/v1.2").statusCode())
            val status = app.send("/api/me/opds-status", cookie = reader)
            assertFalse(TestJson.readTree(String(status.body())).path("opdsAllowed").asBoolean())
            assertEquals(200, app.send("/api/settings/opds", "PUT", """{"allowed":true}""", admin).statusCode())
            assertEquals(200, app.opds("/api/opds/v1.2", opds).statusCode())

            // Neither the key nor the Basic credentials reach the logs.
            val logs = String(app.send("/api/logs", cookie = admin).body())
            assertFalse(logs.contains(opds))
            assertFalse(logs.contains(basic("opds", opds).removePrefix("Basic ")))
        }
    }

    @Test
    fun `feeds, the page stream, progress and whole chapters follow the key and the owner`() {
        start().use { app ->
            val admin = TestSessions.signIn("http://127.0.0.1:${app.port}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val (readerId, reader) = app.user(admin, "leitor", "reader")
            val (_, other) = app.user(admin, "outro", "reader")
            val (keyId, key) = app.key(reader, """["opds"]""")
            val (_, otherKey) = app.key(other, """["opds"]""")
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            val work = seed.library.add(seed.snapshot("Work", "manga", listOf("ch1" to "1", "ch2" to "2", "ch3" to "3")))
            val adult = seed.library.add(seed.snapshot("Adult", "adult", listOf("a1" to "1")))
            val add = """{"libraryIds":["${work.libraryId}","${adult.libraryId}"]}"""
            assertEquals(204, app.send("/api/me/library/entries", "POST", add, reader).statusCode())
            val nsfw = app.send("/api/library/entries/${adult.libraryId}/nsfw", "PUT", """{"value":"YES","expected":"NO"}""", admin)
            assertEquals(200, nsfw.statusCode(), String(nsfw.body()))
            assertNotNull(
                app
                    .get(
                        LibraryCoverStore::class.java,
                    ).save(work.libraryId, work.bindingRevision, "image/png", ReadingLibraryFixture.png(8, 8), null),
            )
            seed.complete("job-1", "ch1", cbz = false, imageCount = 3)
            seed.complete("job-2", "ch2", cbz = true)
            seed.complete("job-a", "a1", cbz = true, mangaId = "adult", workFolder = "manga-Adult-0123abcd")

            // Library and search, NSFW hidden by the OPDS preference only.
            val library = app.opds("/api/opds/v1.2/library", key).xml()
            assertEquals(listOf("Work"), library.entries().map { it.title() })
            val workEntry = library.entries().single()
            assertTrue(workEntry.href("http://opds-spec.org/image/thumbnail").contains("/works/${work.libraryId}/cover"))
            assertEquals(
                listOf("Work"),
                app
                    .opds("/api/opds/v1.2/library?q=wor", key)
                    .xml()
                    .entries()
                    .map { it.title() },
            )
            assertEquals(
                0,
                app
                    .opds("/api/opds/v1.2/library?q=zzz", key)
                    .xml()
                    .entries()
                    .size,
            )
            assertEquals(200, app.send("/api/me/nsfw-preference", "PUT", """{"hideNsfwOpds":false}""", reader).statusCode())
            assertEquals(
                listOf("Adult", "Work"),
                app
                    .opds("/api/opds/v1.2/library", key)
                    .xml()
                    .entries()
                    .map { it.title() },
            )
            assertEquals(200, app.send("/api/me/nsfw-preference", "PUT", """{"hideNsfwOpds":true}""", reader).statusCode())
            assertEquals(200, app.opds("/api/opds/v1.2/works/${adult.libraryId}", key).statusCode(), "a direct link is never blocked")
            assertEquals(404, app.opds("/api/opds/v1.2/works/${work.libraryId}", otherKey).statusCode())
            val search = app.opds("/api/opds/v1.2/search", key)
            assertTrue(String(search.body()).contains("/api/opds/v1.2/library?q={searchTerms}"))

            // Personal categories: the owner's only.
            val created = app.send("/api/me/categories", "POST", """{"name":"Favoritos"}""", reader)
            val categoryId = TestJson.readTree(String(created.body())).path("id").asString()
            val assign = """{"categoryIds":["$categoryId"]}"""
            assertEquals(200, app.send("/api/me/library/entries/${work.libraryId}/categories", "PUT", assign, reader).statusCode())
            assertEquals(
                listOf("Favoritos"),
                app
                    .opds("/api/opds/v1.2/categories", key)
                    .xml()
                    .entries()
                    .map { it.title() },
            )
            assertEquals(
                listOf("Work"),
                app
                    .opds("/api/opds/v1.2/categories/$categoryId", key)
                    .xml()
                    .entries()
                    .map { it.title() },
            )
            assertEquals(404, app.opds("/api/opds/v1.2/categories/$categoryId", otherKey).statusCode())

            // The work feed lists downloaded chapters only, with the file and the page stream.
            val workFeed = app.opds("/api/opds/v1.2/works/${work.libraryId}", key)
            assertTrue(workFeed.header("Content-Type").startsWith("application/atom+xml;profile=opds-catalog;kind=acquisition"))
            val chapters = workFeed.xml().entries()
            assertEquals(listOf("[○↧] Chapter 1", "[○↧] Chapter 2"), chapters.map { it.title() })
            val first = chapters.first()
            val acquisition = checkNotNull(first.link("http://opds-spec.org/acquisition"))
            assertEquals("application/vnd.comicbook+zip", acquisition.getAttribute("type"))
            val stream = checkNotNull(first.link("http://vaemendis.net/opds-pse/stream"))
            assertEquals("3", stream.getAttributeNS(PSE, "count"))
            assertEquals("image/png", stream.getAttribute("type"))
            assertEquals("", stream.getAttributeNS(PSE, "lastRead"))
            val pages = stream.getAttribute("href")
            assertTrue(pages.endsWith("/pages/{pageNumber}"), pages)

            // Streaming: the first page never starts the chapter, later ones move it, the last one completes it.
            val progress = app.get(ReadingProgressService::class.java)
            val ch1 = ChapterIdentity(ReadingLibraryFixture.SOURCE, "manga", "ch1")
            val page0 = app.opds(pages.replace("{pageNumber}", "0"), key)
            assertEquals(200, page0.statusCode())
            assertEquals("image/png", page0.header("Content-Type"))
            assertNull(progress.chapter(readerId, ch1))
            assertEquals(200, app.opds(pages.replace("{pageNumber}", "1"), key).statusCode())
            assertEquals(ReadingState.READING, progress.chapter(readerId, ch1)?.state)
            assertEquals(1, progress.chapter(readerId, ch1)?.position?.imageIndex)
            val resumed =
                app
                    .opds("/api/opds/v1.2/works/${work.libraryId}", key)
                    .xml()
                    .entries()
                    .first()
            assertEquals("[◐↧] Chapter 1", resumed.title())
            assertEquals("2", resumed.link("http://vaemendis.net/opds-pse/stream")?.getAttributeNS(PSE, "lastRead"))
            assertTrue(
                resumed
                    .link("http://vaemendis.net/opds-pse/stream")
                    ?.getAttributeNS(PSE, "lastReadDate")
                    .orEmpty()
                    .endsWith("Z"),
            )
            assertEquals(404, app.opds(pages.replace("{pageNumber}", "3"), key).statusCode())
            assertEquals(
                404,
                app
                    .opds(
                        pages.replace(Regex("versions/[^/]+/"), "versions/0000000000000000/").replace("{pageNumber}", "1"),
                        key,
                    ).statusCode(),
            )
            assertEquals(200, app.opds(pages.replace("{pageNumber}", "2"), key).statusCode())
            assertEquals(ReadingState.READ, progress.chapter(readerId, ch1)?.state)
            val history = app.opds("/api/opds/v1.2/history", key).xml().entries()
            assertEquals(listOf("[●↧] Work - Chapter 1"), history.map { it.title() })

            // A history entry without a download links to its work only, and NSFW works stay hidden.
            val ch3 = ChapterIdentity(ReadingLibraryFixture.SOURCE, "manga", "ch3")
            progress.savePosition(readerId, ch3, ReadingPosition(1, 1, 1), 0)
            progress.savePosition(readerId, ChapterIdentity(ReadingLibraryFixture.SOURCE, "adult", "a1"), ReadingPosition(1, 1, 1), 0)
            val recent = app.opds("/api/opds/v1.2/history", key).xml().entries()
            assertEquals(listOf("[◐] Work - Chapter 3"), recent.map { it.title() }, "one entry per work, without the NSFW one")
            assertNull(recent.single().link("http://opds-spec.org/acquisition"))
            assertTrue(recent.single().href("related").endsWith("/works/${work.libraryId}"))
            assertEquals(200, app.send("/api/me/nsfw-preference", "PUT", """{"hideNsfwOpds":false}""", reader).statusCode())
            assertEquals(
                2,
                app
                    .opds("/api/opds/v1.2/history", key)
                    .xml()
                    .entries()
                    .size,
            )
            assertEquals(200, app.send("/api/me/nsfw-preference", "PUT", """{"hideNsfwOpds":true}""", reader).statusCode())

            // A key that does not record progress streams without changing anything, and the title can be plain.
            val quiet = """{"recordProgress":false,"markReadOnDownload":true,"titleState":false,"cbzMediaType":"legacy","automations":[]}"""
            assertEquals(200, app.send("/api/me/reading-api-keys/$keyId/opds", "PUT", quiet, reader).statusCode())
            val ch2 = ChapterIdentity(ReadingLibraryFixture.SOURCE, "manga", "ch2")
            val second =
                app
                    .opds("/api/opds/v1.2/works/${work.libraryId}", key)
                    .xml()
                    .entries()
                    .last()
            assertEquals("Chapter 2", second.title())
            val secondPages = second.href("http://vaemendis.net/opds-pse/stream")
            assertEquals(200, app.opds(secondPages.replace("{pageNumber}", "1"), key).statusCode())
            assertNull(progress.chapter(readerId, ch2))

            // Whole chapters: a folder becomes a CBZ without the platform manifest; a stored CBZ goes as it is.
            val file1 =
                app
                    .opds(
                        "/api/opds/v1.2/works/${work.libraryId}",
                        key,
                    ).xml()
                    .entries()
                    .first()
                    .href("http://opds-spec.org/acquisition")
            val folder = app.opds(file1, key)
            assertEquals(200, folder.statusCode())
            assertEquals("application/x-cbz", folder.header("Content-Type"))
            assertTrue(folder.header("Content-Disposition").startsWith("attachment;"))
            assertEquals(3, names(folder.body()).size)
            assertFalse(names(folder.body()).contains("manifest.json"))
            val file2 = second.href("http://opds-spec.org/acquisition")
            val head = app.opds(file2, key, method = "HEAD")
            assertEquals(200, head.statusCode())
            assertEquals(0, head.body().size)
            assertNull(progress.chapter(readerId, ch2), "HEAD never marks the chapter read")
            val partial = app.opds(file2, key, headers = mapOf("Range" to "bytes=0-9"))
            assertEquals(206, partial.statusCode())
            assertEquals(10, partial.body().size)
            assertNull(progress.chapter(readerId, ch2), "a partial response never marks the chapter read")
            val stored = Files.readAllBytes(seed.output("job-2"))
            val whole = app.opds(file2, key)
            assertEquals(200, whole.statusCode())
            assertEquals(stored.size.toString(), whole.header("Content-Length"))
            assertArrayEquals(stored, whole.body())
            assertArrayEquals(stored.copyOfRange(0, 10), partial.body())
            // The mark follows the end of the response, a moment after the client has every byte.
            val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
            while (progress.chapter(readerId, ch2)?.state != ReadingState.READ && System.nanoTime() < deadline) Thread.onSpinWait()
            assertEquals(ReadingState.READ, progress.chapter(readerId, ch2)?.state, "the whole download marks it read")

            // Updates of the personal library, in the same acquisition format.
            assertEquals(200, app.opds("/api/opds/v1.2/updates", key).statusCode())
        }
    }

    @Test
    fun `feed labels follow the owner's language, then the client's`() {
        start().use { app ->
            val admin = TestSessions.signIn("http://127.0.0.1:${app.port}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val (_, reader) = app.user(admin, "leitor", "reader")
            val (_, key) = app.key(reader, """["opds"]""")

            fun titles(language: String) =
                app
                    .opds("/api/opds/v1.2", key, headers = mapOf("Accept-Language" to language))
                    .xml()
                    .entries()
                    .map { it.title() }
            assertEquals(listOf("Biblioteca", "Categorias", "Histórico de leitura", "Atualizações de capítulos"), titles("pt-BR,pt;q=0.9"))
            assertEquals(listOf("Library", "Categories", "Reading history", "Chapter updates"), titles("fr-FR"))
            assertEquals(200, app.send("/api/me/language", "PUT", """{"language":"en-us"}""", reader).statusCode())
            assertEquals("Library", titles("pt-BR").first())
        }
    }

    @Test
    fun `a client follows the catalog from the root to a chapter under the deployment prefix`() {
        Files.writeString(Files.createDirectories(directory.resolve("static")).resolve("index.html"), INDEX)
        val properties =
            mapOf(
                "manga.data-directory" to directory.resolve("business").toString(),
                "manga.download-directory" to downloads.toString(),
                "manga.scheduler-enabled" to "false",
                "manga.base-path" to "exemplo/",
            )
        TestServer.start(directory, properties = properties).use { app ->
            val admin = TestSessions.signIn("http://127.0.0.1:${app.port}/exemplo/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val created = app.send("/exemplo/api/me/reading-api-keys", "POST", """{"name":"Tablet","scopes":["opds"]}""", admin)
            assertEquals(201, created.statusCode(), String(created.body()))
            val key =
                TestJson
                    .readTree(String(created.body()))
                    .path("secret")
                    .asString()
                    .also { secrets += it }
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            val work = seed.library.add(seed.snapshot("Work", "manga", listOf("ch1" to "1")))
            val add = """{"libraryIds":["${work.libraryId}"]}"""
            assertEquals(204, app.send("/exemplo/api/me/library/entries", "POST", add, admin).statusCode())
            seed.complete("job-1", "ch1", cbz = false, imageCount = 3)

            // From the root to the library, the work and the chapter, by the links the feeds give.
            val root = app.opds("/exemplo/api/opds/v1.2", key).xml()
            val library = root.entries().single { it.title() == "Library" }.href("subsection")
            val workHref =
                app
                    .opds(library, key)
                    .xml()
                    .entries()
                    .single()
                    .href("subsection")
            val chapter =
                app
                    .opds(workHref, key)
                    .xml()
                    .entries()
                    .single()
            val stream = chapter.href("http://vaemendis.net/opds-pse/stream")
            val file = chapter.href("http://opds-spec.org/acquisition")
            listOf(library, workHref, stream, file).forEach { assertTrue(it.startsWith("/exemplo/api/opds/v1.2/"), it) }
            assertEquals(3, names(app.opds(file, key).body()).size)
            assertEquals(200, app.opds(stream.replace("{pageNumber}", "1"), key).statusCode())

            // The reading shows in the session API: progress and history.
            val progress =
                app.send(
                    "/exemplo/api/me/reading-progress?sourceId=${ReadingLibraryFixture.SOURCE}&mangaId=manga",
                    cookie = admin,
                )
            val chapters = TestJson.readTree(String(progress.body())).path("chapters")
            val ch1 = (0 until chapters.size()).map(chapters::path).single { it.path("chapterId").asString() == "ch1" }
            assertEquals("reading", ch1.path("state").asString())
            val history = TestJson.readTree(String(app.send("/exemplo/api/me/reading-history", cookie = admin).body()))
            assertEquals(
                "ch1",
                history
                    .path("entries")
                    .path(0)
                    .path("chapterId")
                    .asString(),
            )
        }
    }

    private fun names(zip: ByteArray): List<String> =
        ZipInputStream(ByteArrayInputStream(zip)).use { input ->
            generateSequence { input.nextEntry }.map { it.name }.toList()
        }

    private companion object {
        const val ATOM = "http://www.w3.org/2005/Atom"
        const val PSE = "http://vaemendis.net/opds-pse/ns"
        const val INDEX = "<!doctype html><base href=\"/\"><title>SPA</title>"
    }
}
