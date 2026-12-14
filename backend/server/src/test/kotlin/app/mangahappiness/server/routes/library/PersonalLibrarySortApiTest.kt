package app.mangahappiness.server.routes.library

import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path

class PersonalLibrarySortApiTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `rank personal works by latest known chapter or title before paginating`() {
        val downloads = directory.resolve("downloads")
        TestServer
            .start(
                directory,
                properties =
                    mapOf(
                        "manga.data-directory" to directory.resolve("data").toString(),
                        "manga.download-directory" to downloads.toString(),
                        "manga.scheduler-enabled" to "false",
                    ),
            ).use { app ->
                val cookie = TestSessions.cookie(app)
                val client = HttpClient.newHttpClient()
                val seed = ReadingLibraryFixture(app, downloads).also { it.install() }

                fun work(
                    title: String,
                    id: String,
                    release: String?,
                ) = seed.library
                    .add(
                        seed.snapshot(title, id, listOf("$id-ch1" to "1"), release?.let { mapOf("$id-ch1" to it) }.orEmpty()),
                    ).libraryId
                val oldest = work("Alpha", "a", "2026-02-02")
                val newest = work("Zeta", "z", "2026-12-01T03:00:00+03:00")
                val sameDate = work("Omega", "o", "2026-12-01T00:00:00Z")
                val invalid = work("Beta", "b", "2026-99-01")
                val missing = work("Gamma", "g", null)
                work("Unlinked", "u", "2026-12-02")

                fun request(
                    query: String = "",
                    body: String? = null,
                ) = client.send(
                    HttpRequest
                        .newBuilder(URI("${app.base}/api/me/library$query"))
                        .header("Cookie", cookie)
                        .header("Content-Type", "application/json")
                        .let { if (body == null) it.GET() else it.POST(HttpRequest.BodyPublishers.ofString(body)) }
                        .build(),
                    HttpResponse.BodyHandlers.ofByteArray(),
                )
                assertEquals(
                    204,
                    request(
                        "/entries",
                        """{"libraryIds":["$oldest","$newest","$sameDate","$invalid","$missing"]}""",
                    ).statusCode(),
                )
                assertEquals(5, TestJson.readTree(request().body()).size())

                fun titles(query: String) = TestJson.readTree(request(query).body()).path("items").map { it.path("title").asString() }
                assertEquals(listOf("Omega", "Zeta"), titles("?size=2"))
                assertEquals(listOf("Alpha", "Beta", "Gamma"), titles("?size=2&page=2") + titles("?size=2&page=3"))
                assertEquals(listOf("Alpha", "Beta", "Gamma", "Omega", "Zeta"), titles("?sort=title-asc"))
                assertEquals(listOf("Zeta", "Omega", "Gamma", "Beta", "Alpha"), titles("?sort=title-desc"))
                assertEquals(listOf("Gamma", "Alpha"), titles("?q=am&sort=title-desc") + titles("?q=al&sort=title-desc"))
                assertTrue(titles("?q=Unlinked").isEmpty())
                assertEquals(400, request("?sort=unknown").statusCode())
            }
    }
}
