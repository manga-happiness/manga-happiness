package app.mangahappiness.server.composition

import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.application.stores.WorkFolderStore
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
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

/** The folders of works while the server runs: unified once in the background after an upgrade, under a reading client. */
@Timeout(120)
class WorkFolderStartupTest {
    @TempDir
    lateinit var directory: Path
    private val downloads by lazy { Files.createDirectories(directory.resolve("downloads")).toRealPath() }

    private fun folders(): Set<String> =
        Files.list(downloads.resolve("library")).use { list -> list.map { it.fileName.toString() }.toList().toSet() }

    private fun call(
        app: TestServer,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
    ): HttpResponse<ByteArray> {
        val request = HttpRequest.newBuilder(URI("${app.base}$path")).header("Origin", app.base)
        headers.forEach(request::header)
        if (body ==
            null
        ) {
            request.GET()
        } else {
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body))
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    /** A library work with two chapters downloaded in two folders of the previous layout. */
    private fun split(app: TestServer): LibraryEntry {
        val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
        val entry = seed.library.add(seed.snapshot("Work", "manga", listOf("ch2" to "2", "ch1" to "1")))
        seed.complete("job-1", "ch1", cbz = false, workFolder = "manga-Old name-0123abcd")
        seed.complete("job-2", "ch2", cbz = true, workFolder = "manga-Work-0123abcd")
        return entry
    }

    @Test
    fun `an upgraded server unifies the folders while it serves, and a second start moves nothing`() {
        val entry = TestServer.start(directory, downloads, mapOf("manga.scheduler-enabled" to "false")).use(::split)
        assertEquals(setOf("manga-Old name-0123abcd", "manga-Work-0123abcd"), folders())
        val folder = "Work [${entry.libraryId}]"

        TestServer.start(directory, downloads, mapOf("manga.scheduler-enabled" to "true")).use { app ->
            val deadline = System.nanoTime() + 60_000_000_000
            while (folders() != setOf(folder) && System.nanoTime() < deadline) Thread.sleep(50)
            assertEquals(setOf(folder), folders())
        }
        val times = files(folder)
        TestServer.start(directory, downloads, mapOf("manga.scheduler-enabled" to "true")).use { app ->
            Thread.sleep(1_500)
            assertEquals(setOf(folder), folders())
            assertEquals(times, files(folder))
            assertTrue(app.get(WorkFolderStore::class.java).waiting().isEmpty())
            val chapters = app.get(DownloadedChapterStore::class.java).all()
            assertTrue(chapters.all { it.relativePath.startsWith("library/$folder/") })
        }
    }

    private fun files(folder: String) =
        Files.walk(downloads.resolve("library").resolve(folder)).use { list ->
            list.filter(Files::isRegularFile).toList().associate { it.toString() to Files.getLastModifiedTime(it) }
        }

    @Test
    fun `a client that lists a chapter reads its pages from before and after a move`() {
        TestServer.start(directory, downloads, mapOf("manga.scheduler-enabled" to "false")).use { app ->
            val admin = TestSessions.signIn("${app.base}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val entry = split(app)
            val owner =
                app
                    .get(UserStore::class.java)
                    .users()
                    .single()
                    .id
            app.get(PersonalLibraryStore::class.java).add(owner, setOf(entry.libraryId))
            val created = call(app, "/api/me/reading-api-keys", mapOf("Cookie" to admin), """{"name":"phone"}""")
            val key = mapOf("X-API-Key" to TestJson.readTree(created.body()).path("secret").asString())
            val api = "/api/reading/v1"

            fun chapters() = String(call(app, "$api/manga/${entry.libraryId}/chapters", key).body())
            val listed = chapters()
            val chapter =
                TestJson
                    .readTree(listed.toByteArray())
                    .path("items")
                    .path(0)
                    .path("id")
                    .asString()
            val pages = call(app, "$api/chapters/$chapter/pages", key)
            assertEquals(200, pages.statusCode(), String(pages.body()))
            val page =
                TestJson
                    .readTree(pages.body())
                    .path("pages")
                    .path(0)
                    .path("id")
                    .asString()
            val image = call(app, "$api/chapters/$chapter/pages/$page", key)
            assertEquals(200, image.statusCode())

            fun unchanged() {
                assertEquals(listed, chapters())
                assertArrayEquals(pages.body(), call(app, "$api/chapters/$chapter/pages", key).body())
                val again = call(app, "$api/chapters/$chapter/pages/$page", key)
                assertEquals(200, again.statusCode())
                assertArrayEquals(image.body(), again.body())
            }

            val folders = app.components.downloads.folders
            folders.unite()
            unchanged()
            // The disk already has the new place and the database not yet: the request settles it.
            val store = app.get(DownloadedChapterStore::class.java)
            val moved = checkNotNull(store.downloaded("job-1"))
            val previous = "library/manga-Old name-0123abcd/${moved.relativePath.substringAfterLast('/')}"
            assertTrue(store.moved("job-1", moved.relativePath, previous))
            unchanged()
            assertEquals(moved.relativePath, store.downloaded("job-1")?.relativePath)
            assertEquals(setOf("Work [${entry.libraryId}]"), folders())
        }
    }
}
