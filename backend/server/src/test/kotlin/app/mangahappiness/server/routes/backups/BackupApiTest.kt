package app.mangahappiness.server.routes.backups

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
import java.time.Duration

/** Backups are for administrators only; files stream as stored and nothing secret is ever returned. */
@Timeout(180)
class BackupApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()

    private fun TestServer.call(
        path: String,
        cookie: String,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(URI("$base/api$path"))
                .timeout(Duration.ofSeconds(60))
                .header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun TestServer.account(
        admin: String,
        name: String,
        role: String,
    ): String {
        val created = call("/users", admin, "POST", """{"username":"$name","password":"$name-password","role":"$role"}""")
        assertEquals(200, created.statusCode(), created.body())
        return TestSessions.signIn("$base/api", "/auth/login", name, "$name-password")
    }

    private val settings =
        """{"groups":["settings","users","server-library"],"intervalHours":24,"usePassword":false,"enabled":false,""" +
            """"retention":5}"""

    @Test
    fun `curators and readers are forbidden on every backup route and nothing is created`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val curator = app.account(admin, "caio", "curator")
            val reader = app.account(admin, "rita", "reader")
            val routes =
                listOf(
                    Triple("/backups", "GET", null),
                    Triple("/backups", "POST", """{"groups":["users"]}"""),
                    Triple("/backups/settings", "PUT", settings),
                    Triple("/backups/password", "PUT", """{"password":"x"}"""),
                    Triple("/backups/password", "DELETE", null),
                    Triple("/backups/files/manga-happiness-20260101-000000-manual-00000000.mhbackup", "GET", null),
                    Triple("/backups/files/manga-happiness-20260101-000000-manual-00000000.mhbackup", "DELETE", null),
                )
            for (cookie in listOf(curator, reader)) {
                for ((path, method, body) in routes) {
                    assertEquals(403, app.call(path, cookie, method, body).statusCode(), "$method $path")
                }
            }
            val backups = app.components.backups.directory
            assertTrue(
                Files.notExists(backups) || Files.list(backups).use { files -> files.noneMatch { it.toString().endsWith(".mhbackup") } },
            )
        }
    }

    @Test
    fun `an administrator creates, lists, downloads and deletes backups`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val rejected = app.call("/backups", admin, "POST", """{"groups":["personal-libraries"]}""")
            assertEquals(400, rejected.statusCode())
            assertTrue("BACKUP_INVALID_GROUPS" in rejected.body())

            assertEquals(400, app.call("/backups", admin, "POST", """{"groups":["reading"]}""").statusCode(), "reading needs users")
            assertEquals(
                400,
                app.call("/backups", admin, "POST", """{"groups":["server-default-categories"]}""").statusCode(),
                "server defaults need the server library",
            )
            assertEquals(
                400,
                app
                    .call("/backups", admin, "POST", """{"groups":["users","server-library","personal-default-categories"]}""")
                    .statusCode(),
                "personal defaults need the personal libraries",
            )
            assertEquals(400, app.call("/backups", admin, "POST", """{"groups":[]}""").statusCode(), "a backup needs a group")
            val withoutUsers = app.call("/backups", admin, "POST", """{"groups":["settings","server-library"]}""")
            assertEquals(200, withoutUsers.statusCode(), withoutUsers.body())
            assertTrue(""""users"""" !in withoutUsers.body(), "users are optional")

            val created = app.call("/backups", admin, "POST", """{"groups":["settings","users","server-library","personal-libraries"]}""")
            assertEquals(200, created.statusCode(), created.body())
            assertEquals("no-store", created.headers().firstValue("Cache-Control").orElse(""))
            val id = Regex(""""id":"([^"]+)"""").find(created.body())!!.groupValues[1]
            assertTrue(""""origin":"MANUAL"""" in created.body())
            assertTrue(""""users"""" in created.body())

            val overview = app.call("/backups", admin)
            assertEquals(200, overview.statusCode())
            assertTrue(id in overview.body())
            assertEquals("no-store", overview.headers().firstValue("Cache-Control").orElse(""))

            val download =
                http.send(
                    HttpRequest
                        .newBuilder(URI("${app.base}/api/backups/files/$id"))
                        .header("Cookie", admin)
                        .build(),
                    HttpResponse.BodyHandlers.ofByteArray(),
                )
            assertEquals(200, download.statusCode())
            assertEquals("no-store", download.headers().firstValue("Cache-Control").orElse(""))
            assertTrue(
                download
                    .headers()
                    .firstValue("Content-Disposition")
                    .orElse("")
                    .contains(id),
            )
            assertTrue(
                download.body().contentEquals(
                    Files.readAllBytes(
                        app.components.backups.directory
                            .resolve(id),
                    ),
                ),
            )
            assertEquals("MHBACKUP", download.body().copyOf(8).decodeToString())

            assertEquals(404, app.call("/backups/files/..%2Fbusiness.sqlite", admin).statusCode())
            assertEquals(204, app.call("/backups/files/$id", admin, "DELETE").statusCode())
            assertEquals(404, app.call("/backups/files/$id", admin, "DELETE").statusCode())
            assertFalse(id in app.call("/backups", admin).body())
        }
    }

    @Test
    fun `a manual backup takes its own password and the schedule password is never returned nor used by it`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val manual = "senha-so-deste-backup"
            val created = app.call("/backups", admin, "POST", """{"groups":["users"],"password":"$manual"}""")
            assertEquals(200, created.statusCode(), created.body())
            assertTrue(""""encrypted":true""" in created.body(), created.body())
            assertFalse(manual in created.body())
            assertTrue(""""passwordSet":false""" in app.call("/backups", admin).body(), "a manual password is never stored")
            assertEquals(400, app.call("/backups", admin, "POST", """{"groups":["users"],"password":""}""").statusCode())

            // The schedule password is only for automatic backups.
            val password = "segredo-do-agendamento-123"
            assertEquals(204, app.call("/backups/password", admin, "PUT", """{"password":"$password"}""").statusCode())
            val overview = app.call("/backups", admin)
            assertTrue(""""passwordSet":true""" in overview.body())
            assertFalse(password in overview.body())
            val plain = app.call("/backups", admin, "POST", """{"groups":["users"]}""")
            assertTrue(""""encrypted":false""" in plain.body(), plain.body())

            assertEquals(2, Regex(""""origin":"MANUAL"""").findAll(app.call("/backups", admin).body()).count())

            // Turning the schedule on with "use password" needs a password; removing it is allowed.
            assertEquals(204, app.call("/backups/password", admin, "DELETE").statusCode())
            val enabled = settings.replace(""""usePassword":false,"enabled":false""", """"usePassword":true,"enabled":true""")
            val refused = app.call("/backups/settings", admin, "PUT", enabled)
            assertEquals(400, refused.statusCode())
            assertTrue("BACKUP_PASSWORD_REQUIRED" in refused.body())
            val saved = app.call("/backups/settings", admin, "PUT", settings.replace("\"intervalHours\":24", "\"intervalHours\":12"))
            assertEquals(200, saved.statusCode(), saved.body())
            assertTrue(""""intervalHours":12""" in saved.body())
            assertEquals(
                400,
                app.call("/backups/settings", admin, "PUT", settings.replace("\"intervalHours\":24", "\"intervalHours\":721")).statusCode(),
            )
            assertEquals(
                400,
                app
                    .call(
                        "/backups/settings",
                        admin,
                        "PUT",
                        settings.replace("\"server-library\"]", "\"personal-libraries\"]"),
                    ).statusCode(),
            )
        }
    }
}
