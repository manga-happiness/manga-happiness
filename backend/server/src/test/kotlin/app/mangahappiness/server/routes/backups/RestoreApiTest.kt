package app.mangahappiness.server.routes.backups

import app.mangahappiness.infrastructure.backup.BackupFileFormat
import app.mangahappiness.infrastructure.backup.BackupHeader
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.flywaydb.core.Flyway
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The first restore step: only administrators, typed refusals that change nothing, and older copies migrated. */
@Timeout(240)
class RestoreApiTest {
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

    private fun TestServer.upload(
        cookie: String,
        file: ByteArray,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("$base/api/restore/file"))
                .header("Cookie", cookie)
                .header("Content-Type", "application/octet-stream")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(file))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun TestServer.backup(
        cookie: String,
        password: String? = null,
    ): ByteArray {
        val secret = password?.let { ""","password":"$it"""" }.orEmpty()
        val created = call("/backups", cookie, "POST", """{"groups":["settings","users","server-library","personal-libraries"]$secret}""")
        assertEquals(200, created.statusCode(), created.body())
        val id =
            TestJson
                .readTree(created.body())
                .path("id")
                .asString()
        return Files.readAllBytes(components.backups.directory.resolve(id))
    }

    /** Starts a session, uploads [file] and opens it with [password]; returns the answer of the open step. */
    private fun TestServer.open(
        cookie: String,
        file: ByteArray,
        password: String? = null,
    ): HttpResponse<String> {
        call("/restore", cookie, "DELETE")
        assertEquals(200, call("/restore", cookie, "POST", """{"keepDownloads":false}""").statusCode())
        val uploaded = upload(cookie, file)
        if (uploaded.statusCode() != 200) return uploaded
        val body = if (password == null) "{}" else """{"password":"$password"}"""
        return call("/restore/open", cookie, "POST", body)
    }

    private fun TestServer.unchanged(cookie: String) {
        val restore = TestJson.readTree(call("/restore", cookie).body())
        assertEquals("FILE", restore.path("session").path("step").asString())
        assertFalse(Files.exists(components.restore.directory.resolve("apply.json")))
        assertFalse(Files.exists(components.restore.directory.resolve("prepared.sqlite")))
        assertEquals(200, call("/me", cookie).statusCode(), "the administrator session goes on")
    }

    @Test
    fun `restore routes are forbidden to curators and change nothing`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            assertEquals(
                200,
                app.call("/users", admin, "POST", """{"username":"caio","password":"caio-password","role":"curator"}""").statusCode(),
            )
            val curator = TestSessions.signIn("${app.base}/api", "/auth/login", "caio", "caio-password")
            for ((path, method) in listOf(
                "/restore" to "GET",
                "/restore" to "POST",
                "/restore" to "DELETE",
                "/restore/open" to "POST",
                "/restore/sources/install" to "POST",
                "/restore/works/lib-a" to "PUT",
                "/restore/apply" to "POST",
                "/restore/undo" to "POST",
            )) {
                assertEquals(403, app.call(path, curator, method, "{}").statusCode(), "$method $path")
            }
            assertEquals(403, app.upload(curator, ByteArray(10)).statusCode())
            assertFalse(
                Files.exists(
                    app.components.restore.directory
                        .resolve("session.json"),
                ),
            )
        }
    }

    @Test
    fun `a wrong password, a damaged file, a newer schema and a pre-baseline history are refused without changes`() {
        val newer =
            TestServer
                .start(
                    directory.resolve("newer"),
                    properties =
                        mapOf("manga.sqlite.migration-locations" to "classpath:db/migration,classpath:db/restore-newer"),
                ).use { app -> app.backup(TestSessions.cookie(app)) }
        TestServer.start(directory.resolve("server")).use { app ->
            val admin = TestSessions.cookie(app)
            val encrypted = app.backup(admin, password = "correta")

            val wrong = app.open(admin, encrypted, "errada")
            assertEquals(422, wrong.statusCode())
            assertTrue("BACKUP_WRONG_PASSWORD" in wrong.body())
            assertFalse("users" in wrong.body() && "server-library" in wrong.body(), "nothing of the file is revealed")
            app.unchanged(admin)
            assertEquals(422, app.open(admin, encrypted).statusCode(), "a password is required")

            val damaged = encrypted.copyOf().also { it[it.size - 20] = (it[it.size - 20] + 1).toByte() }
            val corrupted = app.open(admin, damaged, "correta")
            assertEquals(422, corrupted.statusCode())
            assertTrue("BACKUP_CORRUPTED" in corrupted.body(), corrupted.body())
            app.unchanged(admin)

            val notBackup = app.open(admin, "not a backup".toByteArray())
            assertEquals(422, notBackup.statusCode())
            assertTrue("BACKUP_INVALID_FILE" in notBackup.body())

            val tooNew = app.open(admin, newer)
            assertEquals(422, tooNew.statusCode())
            assertTrue("BACKUP_NEWER_SCHEMA" in tooNew.body(), tooNew.body())
            app.unchanged(admin)

            val legacy = app.open(admin, preBaseline())
            assertEquals(422, legacy.statusCode())
            assertTrue("BACKUP_UNSUPPORTED_SCHEMA" in legacy.body(), legacy.body())
            app.unchanged(admin)

            assertEquals(204, app.call("/restore", admin, "DELETE").statusCode())
            assertEquals(
                "null",
                TestJson
                    .readTree(app.call("/restore", admin).body())
                    .path("session")
                    .toString()
                    .ifEmpty { "null" },
            )
        }
    }

    @Test
    fun `an older backup is migrated before the analysis and cancelling keeps the server as it was`() {
        val older = TestServer.start(directory.resolve("older")).use { app -> app.backup(TestSessions.cookie(app)) }
        TestServer
            .start(
                directory.resolve("server"),
                properties =
                    mapOf("manga.sqlite.migration-locations" to "classpath:db/migration,classpath:db/restore-newer"),
            ).use { app ->
                val admin = TestSessions.cookie(app)
                val opened = app.open(admin, older)
                assertEquals(200, opened.statusCode(), opened.body())
                val session = TestJson.readTree(opened.body()).path("session")
                assertEquals("ANALYSIS", session.path("step").asString())
                assertEquals("21", session.path("header").path("schemaVersion").asString())
                assertEquals(1L, session.path("counts").path("users").asLong())
                assertEquals(204, app.call("/restore", admin, "DELETE").statusCode())
                assertFalse(
                    Files.exists(
                        app.components.restore.directory
                            .resolve("prepared.sqlite"),
                    ),
                )
                assertEquals(200, app.call("/me", admin).statusCode())
            }
    }

    @Test
    fun `a partial file skips the steps of groups it lacks and keeps the rest of the server and the restorer signed in`() {
        val home = directory.resolve("partial")
        val admin: String
        val properties = mapOf("manga.restore.exit-on-apply" to "false")
        TestServer.start(home, properties = properties).use { app ->
            admin = TestSessions.cookie(app)
            val created = app.call("/backups", admin, "POST", """{"groups":["settings"]}""")
            val id = TestJson.readTree(created.body()).path("id").asString()
            val file =
                Files.readAllBytes(
                    app.components.backups.directory
                        .resolve(id),
                )
            // An account created after the backup: "Usuários" is not in the file, so it stays.
            val user = app.call("/users", admin, "POST", """{"username":"bia","password":"bia-password-1","role":"reader"}""")
            assertTrue(user.statusCode() in 200..299, user.body())
            assertEquals(200, app.call("/restore", admin, "POST", """{"keepDownloads":true}""").statusCode())
            assertEquals(200, app.upload(admin, file).statusCode())
            val opened = TestJson.readTree(app.call("/restore/open", admin, "POST", "{}").body()).path("session")
            assertEquals(listOf("settings"), opened.path("header").path("groups").map { it.asString() })
            assertTrue(opened.path("account").isNull, "no accounts in the file")
            val confirm = TestJson.readTree(app.call("/restore/sources/review", admin, "POST").body()).path("session")
            assertEquals("CONFIRM", confirm.path("step").asString(), "no sources, works or downloads steps")
            assertEquals(0, confirm.path("deletions").asInt())
            assertEquals(0L, confirm.path("impact").path("sessionsEnding").asLong())
            assertTrue(confirm.path("impact").path("administrator").asBoolean())
            val applied = app.call("/restore/apply", admin, "POST")
            assertEquals(200, applied.statusCode(), applied.body())
        }
        TestServer.start(home, properties = properties).use { app ->
            assertEquals(200, app.call("/me", admin).statusCode(), "the restorer's session survived")
            val report = TestJson.readTree(app.call("/restore", admin).body()).path("report")
            assertEquals(listOf("settings"), report.path("groupsReplaced").map { it.asString() })
            assertTrue("users" in report.path("groupsKept").map { it.asString() })
            assertTrue("bia" in app.call("/users", admin).body())
        }
    }

    @Test
    fun `an account of another server with the restorer's username replaces it and ends the session`() {
        val properties = mapOf("manga.restore.exit-on-apply" to "false")
        val file =
            TestServer.start(directory.resolve("other"), properties = properties).use { app ->
                val cookie = TestSessions.cookie(app)
                val id = TestJson.readTree(app.call("/backups", cookie, "POST", """{"groups":["users"]}""").body()).path("id").asString()
                Files.readAllBytes(
                    app.components.backups.directory
                        .resolve(id),
                )
            }
        val home = directory.resolve("home")
        val admin: String
        TestServer.start(home, properties = properties).use { app ->
            admin = TestSessions.cookie(app)
            app.call("/restore", admin, "POST", """{"keepDownloads":false}""")
            app.upload(admin, file)
            val opened = TestJson.readTree(app.call("/restore/open", admin, "POST", "{}").body()).path("session")
            assertFalse(opened.path("account").path("inFile").asBoolean())
            assertTrue(opened.path("account").path("conflict").asBoolean(), "the file has another account named admin")
            val confirm = TestJson.readTree(app.call("/restore/sources/review", admin, "POST").body()).path("session")
            assertEquals("CONFIRM", confirm.path("step").asString())
            assertTrue(confirm.path("impact").path("sessionsEnding").asLong() >= 1)
            assertEquals(200, app.call("/restore/apply", admin, "POST").statusCode())
        }
        TestServer.start(home, properties = properties).use { app ->
            assertEquals(401, app.call("/me", admin).statusCode(), "the replaced account's session ended")
        }
    }

    /** A backup whose copy carries the history the baseline replaced. */
    private fun preBaseline(): ByteArray {
        val work = Files.createDirectories(directory.resolve("legacy"))
        val database = work.resolve("business.sqlite")
        Flyway
            .configure()
            .dataSource("jdbc:sqlite:${database.toUri()}", null, null)
            .locations("classpath:db/pre-baseline")
            .target("1")
            .load()
            .migrate()
        val body = work.resolve("body.zip")
        ZipOutputStream(Files.newOutputStream(body)).use { zip ->
            zip.putNextEntry(ZipEntry("business.sqlite"))
            Files.newInputStream(database).use { it.copyTo(zip) }
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("sources.json"))
            zip.write("[]".toByteArray())
            zip.closeEntry()
        }
        val file = work.resolve("legacy.mhbackup")
        BackupFileFormat(Argon2PasswordHasher()).write(file, BackupHeader("old", "1", 1, "MANUAL", listOf("users"), false), body, null)
        return Files.readAllBytes(file)
    }
}
