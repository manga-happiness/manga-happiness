package app.mangahappiness.server.routes.library

import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.services.ReadingProgressService
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.application.stores.WorkClassificationStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.library.WorkCheckSchedule
import app.mangahappiness.domain.models.library.WorkNsfw
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.LocalDate

@Timeout(30)
class ChapterUpdateApiTest {
    /** The day [offset] days after 2027-01-01. */
    private fun day(offset: Int): LocalDate = LocalDate.of(2027, 1, 1).plusDays(offset.toLong())

    @TempDir
    lateinit var directory: Path

    @Test
    fun `reader can query their feed and an invalid cursor returns a typed error`() {
        TestServer.start(directory).use { server ->
            val client = HttpClient.newHttpClient()
            val base = "${server.base}/api"
            val admin = TestSessions.cookie(server)
            val create =
                HttpRequest
                    .newBuilder(URI("$base/users"))
                    .header("Cookie", admin)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("""{"username":"leitor","password":"leitor-password","role":"reader"}"""))
                    .build()
            assertEquals(200, client.send(create, HttpResponse.BodyHandlers.ofString()).statusCode())
            val reader = TestSessions.signIn(base, "/auth/login", "leitor", "leitor-password")

            fun updates(
                suffix: String = "",
                cookie: String? = null,
            ): HttpResponse<String> {
                val request = HttpRequest.newBuilder(URI("$base/me/updates$suffix")).GET()
                cookie?.let { request.header("Cookie", it) }
                return client.send(request.build(), HttpResponse.BodyHandlers.ofString())
            }

            assertEquals(401, updates().statusCode())
            val page = updates("?statuses=started", reader)
            assertEquals(200, page.statusCode())
            assertEquals("no-store", page.headers().firstValue("Cache-Control").orElseThrow())
            assertEquals("""{"items":[],"nextCursor":null}""", page.body())
            val invalid = updates("?cursor=not-a-cursor", reader)
            assertEquals(400, invalid.statusCode())
            assertTrue(invalid.body().contains("INVALID_REQUEST"))
            assertEquals("no-store", invalid.headers().firstValue("Cache-Control").orElseThrow())

            val readerId =
                server
                    .get<UserStore>()
                    .users()
                    .single { it.username.value == "leitor" }
                    .id
            val manga = Manga(SourceReference("toon", "work", "{}"), "Scheduled work", status = "ongoing")
            val work = server.get<LibraryRepository>().add(CatalogSnapshot(MangaDetails(manga, emptyList()), 100))
            val schedule = server.components.persistence.component<ChapterCheckStore>()
            schedule.saveSchedule(WorkCheckSchedule(work.libraryId, predictedDate = day(15)))
            server.get<PersonalLibraryStore>().add(readerId, setOf(work.libraryId))

            val path = "/calendar?from=${day(0)}&until=${day(60)}"
            assertEquals(401, updates(path).statusCode())
            assertEquals("""{"items":[]}""", updates(path, admin).body())
            val calendar = updates(path, reader)
            assertEquals(200, calendar.statusCode())
            assertEquals("no-store", calendar.headers().firstValue("Cache-Control").orElseThrow())

            fun item(response: HttpResponse<String>) =
                Json
                    .parseToJsonElement(response.body())
                    .jsonObject
                    .getValue("items")
                    .jsonArray
                    .single()
                    .jsonObject

            val forecast = item(calendar)
            assertEquals(work.libraryId, forecast.getValue("libraryId").jsonPrimitive.content)
            assertEquals("toon", forecast.getValue("sourceId").jsonPrimitive.content)
            assertEquals("Scheduled work", forecast.getValue("title").jsonPrimitive.content)
            assertEquals(day(15).toString(), forecast.getValue("predictedDate").jsonPrimitive.content)
            schedule.saveSchedule(WorkCheckSchedule(work.libraryId, predictedDate = day(18)))
            assertEquals(day(18).toString(), item(updates(path, reader)).getValue("predictedDate").jsonPrimitive.content)

            for (query in listOf(
                "from=${day(0)}",
                "from=x&until=${day(60)}",
                "from=${day(60)}&until=${day(60)}",
                "from=${day(60)}&until=${day(0)}",
                "from=${day(0)}&until=${day(70)}",
                "from=100&until=200",
            )) {
                val invalidRange = updates("/calendar?$query", reader)
                assertEquals(400, invalidRange.statusCode(), query)
                assertTrue(invalidRange.body().contains("INVALID_REQUEST"), query)
            }

            val adultSource = "adult"
            val source =
                AvailableSource(
                    SourceDescriptor(adultSource, "Adult", "en-us", "1.0.0", emptyMap()),
                    1,
                    1,
                    "a".repeat(64),
                    1,
                    true,
                    null,
                    false,
                    SourcePackageReference("{}"),
                    nsfw = true,
                )
            assertTrue(
                server.get<SourceInstallationStore>().createInstallation(
                    SourceInstallation(adultSource, "fixture", SourceOriginKind.LOCAL_BUNDLED, null, null, source, 1),
                ),
            )

            fun release(
                sourceId: String,
                title: String,
            ): String {
                val manga = Manga(SourceReference(sourceId, title, "{}"), title, status = "ongoing")
                val chapter = Chapter(SourceReference(sourceId, "chapter", "{}"), title, "Chapter 1", "1")
                val entry = server.get<LibraryRepository>().add(CatalogSnapshot(MangaDetails(manga, listOf(chapter)), 100))
                schedule.saveSchedule(WorkCheckSchedule(entry.libraryId, predictedDate = day(16)))
                return entry.libraryId
            }

            val inherited = release(adultSource, "Inherited")
            val override = release(adultSource, "Explicit")
            val finished = release("toon", "Completed chapter")
            val all = setOf(work.libraryId, inherited, override, finished)
            val classification = server.components.persistence.component<WorkClassificationStore>()
            assertTrue(
                classification.classify(override, checkNotNull(server.get<LibraryRepository>().entryById(override)).nsfw, WorkNsfw.NO),
            )
            val adminId =
                server
                    .get<UserStore>()
                    .users()
                    .single { it.role == UserRole.ADMIN }
                    .id
            server.get<PersonalLibraryStore>().add(readerId, all)
            server.get<PersonalLibraryStore>().add(adminId, all)

            val progress = server.get<ReadingProgressService>()
            progress.savePosition(readerId, ChapterIdentity(adultSource, "Explicit", "chapter"), ReadingPosition(2, 1, 2), 0)
            progress.savePosition(readerId, ChapterIdentity(adultSource, "Inherited", "chapter"), ReadingPosition(2, 1, 2), 0)
            progress.complete(readerId, ChapterIdentity("toon", "Completed chapter", "chapter"), 0)

            fun resultIds(
                filters: String,
                cookie: String,
            ): Set<String> {
                val response = updates("$path&$filters", cookie)
                assertEquals(200, response.statusCode())
                return Json
                    .parseToJsonElement(response.body())
                    .jsonObject
                    .getValue("items")
                    .jsonArray
                    .mapTo(mutableSetOf()) {
                        it.jsonObject
                            .getValue("libraryId")
                            .jsonPrimitive.content
                    }
            }

            assertEquals(all, resultIds("hideNsfw=false", reader))
            assertEquals(all - inherited, resultIds("hideNsfw=true", reader))
            assertEquals(setOf(override, finished), resultIds("hideNsfw=true&statuses=started,completed", reader))
            assertEquals(emptySet<String>(), resultIds("hideNsfw=true&statuses=started,completed", admin))
        }
    }
}
