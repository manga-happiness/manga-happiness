package app.mangahappiness.server.routes.mihon

import app.mangahappiness.application.models.MihonBackup
import app.mangahappiness.application.models.MihonSource
import app.mangahappiness.application.models.MihonWork
import app.mangahappiness.application.services.SourceLifecycleService
import app.mangahappiness.infrastructure.mihon.TachibkCodec
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestProcesses
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * The server import suggests the offer of a registered repository that declares the backup's
 * upstream source, a curator installs exactly that offer through the session, and the review
 * continues with the installed source. Real package runner fixture, local repository, public API.
 */
@Timeout(120)
class MihonInstallApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson
    private val http = HttpClient.newHttpClient()

    private fun call(
        app: TestServer,
        path: String,
        cookie: String,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(URI("${app.base}/api$path"))
                .timeout(Duration.ofSeconds(30))
                .header("Cookie", cookie)
                .header("Content-Type", if (body == null) "application/octet-stream" else "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.tree(): JsonNode = json.readTree(body())

    private fun waitFor(
        app: TestServer,
        path: String,
        cookie: String,
        done: (JsonNode) -> Boolean,
    ): JsonNode {
        val deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos()
        while (true) {
            val value = call(app, path, cookie).tree()
            if (done(value)) return value
            check(System.nanoTime() < deadline) { "Condition not reached: $value" }
            Thread.sleep(50)
        }
    }

    @Test
    fun `a curator installs only the offer the server import suggested and the review continues`() {
        val root = Path.of(System.getProperty("manga.project.root"))
        val control =
            Files.writeString(
                directory.resolve("control.json"),
                """{"sources":[{"id":"test.package","version":"1.0.0","upstreamSourceId":"$UPSTREAM",""" +
                    """"acceptedUpstreamSourceIds":["$LEGACY"]},""" +
                    """{"id":"second.source","version":"1.0.0"}]}""",
            )
        val process =
            ProcessBuilder("node", root.resolve("packages/extractor-runner/test/kotlin-packages-fixture.mjs").toString())
                .directory(root.toFile())
                .redirectErrorStream(true)
                .also {
                    it.environment()["MANGA_PACKAGE_CONTROL"] = control.toString()
                }.start()
        try {
            val reader = process.inputStream.bufferedReader()
            val deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos()
            while (!reader.ready()) {
                check(process.isAlive && System.nanoTime() < deadline)
                Thread.sleep(10)
            }
            val startup = json.readTree(reader.readLine())
            TestServer
                .start(
                    directory,
                    properties =
                        mapOf(
                            "manga.allow-local-distribution" to "true",
                            "manga.distribution-file-root" to directory.toString(),
                        ),
                ).use { app ->
                    val admin = TestSessions.cookie(app)
                    val repository =
                        call(app, "/source-repositories", admin, "POST", """{"url":"${startup.path("indexUrl").asString()}"}""")
                            .tree()
                            .path("id")
                            .asString()
                    assertEquals(200, call(app, "/source-repositories/$repository/refresh", admin, "POST").statusCode())
                    val created = call(app, "/users", admin, "POST", """{"username":"cura","password":"cura-password","role":"curator"}""")
                    assertEquals(200, created.statusCode(), created.body())
                    val curator = TestSessions.signIn("${app.base}/api", "/auth/login", "cura", "cura-password")

                    val file =
                        ByteArrayOutputStream()
                            .also {
                                TachibkCodec().write(
                                    MihonBackup(
                                        listOf(MihonWork(UPSTREAM, "/manga/1", "Backup work"), MihonWork(LEGACY, "/manga/2", "Old work")),
                                        sources = listOf(MihonSource(UPSTREAM, "Packaged"), MihonSource(LEGACY, "Packaged (old)")),
                                    ),
                                    it,
                                )
                            }.toByteArray()
                    val started =
                        http.send(
                            HttpRequest
                                .newBuilder(URI("${app.base}/api/mihon/server"))
                                .header("Cookie", curator)
                                .header("Content-Type", "application/octet-stream")
                                .POST(HttpRequest.BodyPublishers.ofByteArray(file))
                                .build(),
                            HttpResponse.BodyHandlers.ofString(),
                        )
                    assertEquals(201, started.statusCode(), started.body())
                    val sessionId = started.tree().path("id").asString()
                    val review = waitFor(app, "/mihon/server/$sessionId", curator) { it.path("state").asString() == "REVIEW" }
                    val source = review.path("sources").path(0)
                    assertEquals("MISSING", source.path("state").asString())
                    assertEquals(
                        "NO_SOURCE",
                        review
                            .path("works")
                            .path(0)
                            .path("reason")
                            .asString(),
                    )
                    // Only the offer declaring the backup's upstream source is suggested.
                    assertEquals(1, source.path("offers").size())
                    val offer = source.path("offers").path(0)
                    assertEquals("test.package", offer.path("sourceId").asString())
                    assertEquals(repository, offer.path("repositoryId").asString())
                    // The same offer is suggested for the ID it accepts besides its own.
                    val legacy = review.path("sources").path(1)
                    assertEquals(LEGACY.toString(), legacy.path("upstreamId").asString())
                    assertEquals("MISSING", legacy.path("state").asString())
                    assertEquals(listOf("test.package"), legacy.path("offers").map { it.path("sourceId").asString() })
                    assertEquals(
                        offer.path("offerId").asString(),
                        legacy
                            .path("offers")
                            .path(0)
                            .path("offerId")
                            .asString(),
                    )

                    // The general installation stays for administrators; another offer is refused.
                    val other =
                        call(app, "/source-catalog", admin)
                            .tree()
                            .first { it.path("sourceId").asString() == "second.source" }
                    assertEquals(
                        403,
                        call(
                            app,
                            "/source-installations",
                            curator,
                            "POST",
                            """{"offerId":"${other.path("id").asString()}","catalogRevision":${other.path("catalogRevision").asLong()},""" +
                                """"operationId":"curator-general"}""",
                        ).statusCode(),
                    )
                    assertEquals(
                        403,
                        call(app, "/mihon/server/$sessionId/offers/${other.path("id").asString()}/install", curator, "POST").statusCode(),
                    )

                    // The suggested offer installs through the ordinary installation service.
                    val installing =
                        call(app, "/mihon/server/$sessionId/offers/${offer.path("offerId").asString()}/install", curator, "POST")
                    assertEquals(200, installing.statusCode(), installing.body())
                    val operation = installing.tree().path("operationId").asString()
                    val lifecycle = app.get(SourceLifecycleService::class.java)
                    waitFor(app, "/source-operations/$operation", admin) {
                        lifecycle.reconcile()
                        it.path("phase").asString() == "SUCCEEDED"
                    }
                    waitFor(app, "/source-installations", admin) { installations ->
                        lifecycle.reconcile()
                        installations.any { it.path("sourceId").asString() == "test.package" && it.path("status").asString() == "READY" }
                    }
                    val installations = call(app, "/source-installations", admin).tree()
                    assertEquals(listOf("test.package"), installations.map { it.path("sourceId").asString() })
                    assertEquals(repository, installations.path(0).path("repositoryId").asString())

                    // The review continues: the source now resolves; this package converts no identities.
                    assertEquals(200, call(app, "/mihon/server/$sessionId/resolve", curator, "POST").statusCode())
                    val resolved = waitFor(app, "/mihon/server/$sessionId", curator) { it.path("state").asString() == "REVIEW" }
                    assertEquals(
                        "MATCHED",
                        resolved
                            .path("sources")
                            .path(0)
                            .path("state")
                            .asString(),
                    )
                    assertEquals(
                        "test.package",
                        resolved
                            .path("sources")
                            .path(0)
                            .path("sourceId")
                            .asString(),
                    )
                    assertEquals(
                        "NO_CONVERSION",
                        resolved
                            .path("works")
                            .path(0)
                            .path("reason")
                            .asString(),
                    )
                    assertEquals(
                        0,
                        resolved
                            .path("sources")
                            .path(0)
                            .path("offers")
                            .size(),
                    )
                    // The installed source also resolves the accepted ID it declares.
                    val resolvedLegacy = resolved.path("sources").path(1)
                    assertEquals("MATCHED", resolvedLegacy.path("state").asString())
                    assertEquals("test.package", resolvedLegacy.path("sourceId").asString())
                }
        } finally {
            TestProcesses.stop(process, "close\n")
        }
    }

    private companion object {
        const val UPSTREAM = 4343L
        const val LEGACY = 4141L
    }
}
