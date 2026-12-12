package app.mangahappiness.server.routes.webhooks

import app.mangahappiness.application.services.WebhookCoordinator
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.server.http.query
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.RunnerFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import com.sun.net.httpserver.HttpServer
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The webhook API: owners see their header values only when editing; administrators never do. */
@Timeout(120)
class WebhookApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson
    private val http = HttpClient.newHttpClient()

    @Test
    fun `personal completion snapshots eligibility and uses the existing delivery history`() {
        val business = Files.createDirectories(directory.resolve("business").resolve("data"))
        Flyway
            .configure()
            .dataSource("jdbc:sqlite:${business.resolve("business.sqlite").toUri()}?foreign_keys=on", null, null)
            .locations("classpath:db/migration")
            .load()
            .migrate()
        val received = LinkedBlockingQueue<String>()
        val receiver =
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/") { exchange ->
                    exchange.use {
                        received.add(exchange.requestBody.bufferedReader().readText())
                        exchange.sendResponseHeaders(204, -1)
                    }
                }
                start()
            }
        try {
            checkPersonalCompletion(receiver.address.port, received)
        } finally {
            receiver.stop(0)
        }
    }

    private fun checkPersonalCompletion(
        receiverPort: Int,
        received: LinkedBlockingQueue<String>,
    ) {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val base = "${app.base}/api"
            val readers =
                listOf("ana", "bia").associateWith { name ->
                    val role = if (name == "ana") "reader" else "curator"
                    val account =
                        app.call(
                            "/users",
                            admin,
                            "POST",
                            """{"username":"$name","password":"$name-password","role":"$role"}""",
                        )
                    assertEquals(200, account.statusCode())
                    TestSessions.signIn(base, "/auth/login", name, "$name-password")
                }
            val ana = readers.getValue("ana")
            val bia = readers.getValue("bia")
            val fixture = ReadingLibraryFixture(app, Files.createDirectories(directory.resolve("downloads")).toRealPath())
            RunnerFixture.install(app, directory.resolve("business"))
            val mangaId = "9007199254740993"
            assertEquals(
                200,
                app
                    .call(
                        "/catalog/test.kotlin/search",
                        bia,
                        "POST",
                        """{"query":"Wire","requestId":"personal-library"}""",
                    ).statusCode(),
            )
            val admitted = app.call("/library/test.kotlin/$mangaId", bia, "PUT")
            assertEquals(200, admitted.statusCode(), admitted.body())
            val work = json.readTree(admitted.body()).path("manga")
            val id = work.path("libraryId").asString()
            val title = work.path("title").asString()
            val event = "download.completed_in_my_library"
            val url = "http://127.0.0.1:$receiverPort/hook"
            val hook =
                """
                {"name":"Completion","method":"POST","url":"$url","events":["$event"],
                 "body":"{{work.title}}|{{download.status}}|{{owner.username}}"}
                """.trimIndent()

            fun subscribe(
                cookie: String,
                body: String,
            ): String {
                val response = app.call("/me/webhooks", cookie, "POST", body)
                assertEquals(200, response.statusCode(), response.body())
                return json.readTree(response.body()).path("id").asString()
            }
            val anaHook = subscribe(ana, hook)
            val biaHook = subscribe(bia, hook)
            val excluded = subscribe(ana, hook.dropLast(1) + ""","rule":{"exclude":["UNCATEGORIZED"]}}""")
            val preview = app.call("/me/webhooks/preview", ana, "POST", """{"event":"$event","webhook":$hook}""")
            assertEquals(200, preview.statusCode(), preview.body())
            assertTrue(preview.body().contains("COMPLETED"))
            val addition = """{"libraryIds":["$id"]}"""
            assertEquals(204, app.call("/me/library/entries", ana, "POST", addition).statusCode())
            val category = app.call("/me/categories", ana, "POST", """{"name":"Lendo"}""")
            assertEquals(200, category.statusCode())
            val categoryId = json.readTree(category.body()).path("id").asString()
            val assignment = app.call("/me/library/entries/$id/categories", ana, "PUT", """{"categoryIds":["$categoryId"]}""")
            assertEquals(200, assignment.statusCode())
            val createdKey = app.call("/me/reading-api-keys", ana, "POST", """{"name":"Reader"}""")
            assertEquals(201, createdKey.statusCode())
            val key = json.readTree(createdKey.body()).path("secret").asString()

            fun read(path: String): HttpResponse<String> =
                http.send(
                    HttpRequest.newBuilder(URI("$base/reading/v1/$path")).header("X-API-Key", key).build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
            fixture.complete("first", "first", cbz = true, mangaId = mangaId)
            val chapters = read("manga/$id/chapters")
            assertEquals(200, chapters.statusCode())
            val pages =
                json
                    .readTree(chapters.body())
                    .path("items")
                    .single()
                    .path("pagesUrl")
                    .asString()
            assertEquals(200, read(pages).statusCode())
            assertEquals(204, app.call("/me/library/entries/$id", ana, "DELETE").statusCode())
            assertEquals(204, app.call("/me/library/entries", bia, "POST", addition).statusCode())
            fixture.complete(
                "second",
                "second",
                cbz = true,
                mangaId = mangaId,
                origin = JobOrigin.AUTOMATIC,
                status = JobStatus.COMPLETED_WITH_WARNING,
            )
            for (status in listOf(JobStatus.FAILED, JobStatus.CANCELLED)) {
                val job = fixture.submit(status.name, status.name, mangaId)
                assertTrue(fixture.queue.updateJob(job.copy(status = status, errorCode = "TEST")))
            }
            val deliveries = app.get(WebhookCoordinator::class.java)
            deliveries.tick()
            val first = received.poll(10, TimeUnit.SECONDS)
            val second = received.poll(10, TimeUnit.SECONDS)
            assertEquals(setOf("$title|COMPLETED|ana", "$title|COMPLETED_WITH_WARNING|bia"), setOf(first, second))
            deliveries.tick()
            assertEquals(null, received.poll(300, TimeUnit.MILLISECONDS))
            for ((cookie, hookId) in listOf(ana to anaHook, bia to biaHook)) {
                val history = json.readTree(app.call("/me/webhooks/$hookId/deliveries", cookie).body())
                assertEquals(event, history.single().path("event").asString())
            }
            assertEquals(0, json.readTree(app.call("/me/webhooks/$excluded/deliveries", ana).body()).size())
            assertEquals(204, app.call("/me/library/entries", ana, "POST", addition).statusCode())
            val impact = app.call("/library/entries/$id/affected-accounts", bia)
            assertEquals(2, json.readTree(impact.body()).path("count").asInt())
            val output = fixture.output("first")
            assertEquals(204, app.call("/library/entries/$id", bia, "DELETE").statusCode())
            assertEquals(404, read(pages).statusCode())
            app.components.downloads.outputRemovals
                .run()
            assertFalse(Files.exists(output))
        }
    }

    private fun start(): TestServer =
        TestServer.start(
            directory,
            properties =
                mapOf(
                    "manga.data-directory" to directory.resolve("business").toString(),
                    "manga.download-directory" to directory.resolve("downloads").toString(),
                    "manga.scheduler-enabled" to "false",
                ),
        )

    private fun TestServer.call(
        path: String,
        cookie: String,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(URI("$base/api$path"))
                .timeout(Duration.ofSeconds(30))
                .header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    @Test
    fun `header values appear only in the owner's editor and the overview is for administrators`() {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val base = "${app.base}/api"
            for ((name, role) in listOf("rita" to "reader", "caio" to "curator")) {
                val created = app.call("/users", admin, "POST", """{"username":"$name","password":"$name-password","role":"$role"}""")
                assertEquals(200, created.statusCode(), created.body())
            }
            val reader = TestSessions.signIn(base, "/auth/login", "rita", "rita-password")
            val curator = TestSessions.signIn(base, "/auth/login", "caio", "caio-password")
            val body =
                """
                {"name":"Avisos","method":"POST","url":"https://ntfy.example/topic?title={{work.title}}",
                 "headers":[{"name":"Authorization","value":"Bearer reader-secret"}],
                 "body":"{{event}}","events":["download.finished","intervention.required"]}
                """.trimIndent()
            val created = app.call("/me/webhooks", reader, "POST", body)
            assertEquals(200, created.statusCode(), created.body())
            assertTrue(
                created
                    .headers()
                    .firstValue("Cache-Control")
                    .orElse("")
                    .contains("no-store"),
            )
            val id = json.readTree(created.body()).path("id").asString()

            val listing = app.call("/me/webhooks", reader)
            assertEquals(200, listing.statusCode())
            assertFalse(listing.body().contains("reader-secret"))
            assertTrue(listing.body().contains("Authorization"))

            val editor = app.call("/me/webhooks/$id", reader)
            assertTrue(editor.body().contains("Bearer reader-secret"))
            assertTrue(
                editor
                    .headers()
                    .firstValue("Cache-Control")
                    .orElse("")
                    .contains("no-store"),
            )

            assertEquals(404, app.call("/me/webhooks/$id", curator).statusCode())
            assertEquals(403, app.call("/admin/webhooks", curator).statusCode())
            val overview = app.call("/admin/webhooks", admin)
            assertEquals(200, overview.statusCode())
            assertTrue(overview.body().contains("rita"))
            assertFalse(overview.body().contains("reader-secret"))

            val invalid = app.call("/me/webhooks/$id", reader, "PUT", body.replace("{{event}}", "{{#event}}"))
            assertEquals(400, invalid.statusCode())
            assertEquals("WEBHOOK_INVALID_TEMPLATE", json.readTree(invalid.body()).path("code").asString())

            assertEquals(204, app.call("/me/webhooks/$id", reader, "DELETE").statusCode())
            assertEquals(404, app.call("/me/webhooks/$id", reader).statusCode())
        }
    }
}
