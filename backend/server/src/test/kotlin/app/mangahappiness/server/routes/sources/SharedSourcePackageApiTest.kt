package app.mangahappiness.server.routes.sources

import app.mangahappiness.application.services.SourceLifecycleService
import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisor
import app.mangahappiness.server.http.JSON
import app.mangahappiness.server.http.query
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestProcesses
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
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
import java.time.Duration

/** Installs several sources of one multi-source package through the real runner. */
@Timeout(90)
class SharedSourcePackageApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson

    @Test
    fun `installs uninstalls and updates languages of a shared package independently`() {
        val root = Path.of(System.getProperty("manga.project.root"))
        val control = directory.resolve("control.json")

        fun publish(
            version: String,
            label: String = "",
            ids: List<String> = listOf("en.shared", "pt.shared"),
        ) = Files.writeString(
            control,
            requestJson(mapOf("shared" to mapOf("version" to version, "label" to label, "ids" to ids))),
        )
        publish("1.0.0")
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
                        ),
                ).use { app ->
                    HttpClient.newHttpClient().use { http ->
                        val base = "${app.base}/api"
                        val lifecycle = app.get(SourceLifecycleService::class.java)

                        // A new runner generation starts empty and loads the installed revisions again on demand.
                        fun runner(command: String) {
                            if (command == "stop") app.get(RunnerSupervisor::class.java).restart()
                        }

                        fun call(
                            path: String,
                            method: String = "GET",
                            body: Any? = null,
                        ): JsonNode {
                            val result =
                                http.send(
                                    HttpRequest
                                        .newBuilder(URI(base + path))
                                        .timeout(Duration.ofSeconds(15))
                                        .header("Content-Type", "application/json")
                                        .header("Cookie", TestSessions.cookie(app))
                                        .method(
                                            method,
                                            body?.let { HttpRequest.BodyPublishers.ofString(requestJson(it)) }
                                                ?: HttpRequest.BodyPublishers.noBody(),
                                        ).build(),
                                    HttpResponse.BodyHandlers.ofString(),
                                )
                            check(result.statusCode() in 200..299) { "${result.statusCode()} $path ${result.body()}" }
                            return if (result.body().isBlank()) json.readTree("{}") else json.readTree(result.body())
                        }

                        fun await(id: String) {
                            repeat(200) {
                                lifecycle.reconcile()
                                val phase = call("/source-operations/$id").path("phase").asString()
                                if (phase == "SUCCEEDED") return
                                check(phase !in setOf("FAILED", "CANCELLED")) { call("/source-operations/$id").toString() }
                                Thread.sleep(10)
                            }
                            error("Lifecycle $id did not finish")
                        }

                        fun installation(sourceId: String) =
                            call("/source-installations").firstOrNull {
                                it.path("sourceId").asString() ==
                                    sourceId
                            }

                        fun awaitReady(sourceId: String) {
                            repeat(200) {
                                lifecycle.reconcile()
                                if (installation(sourceId)?.path("status")?.asString() == "READY") return
                                Thread.sleep(20)
                            }
                            error("$sourceId did not become ready: ${installation(sourceId)}")
                        }

                        fun title(sourceId: String) =
                            call("/catalog/$sourceId/search", "POST", mapOf("query" to "Shared"))
                                .path("items")
                                .path(0)
                                .path("title")
                                .asString()

                        val repository =
                            call("/source-repositories", "POST", mapOf("url" to startup.path("indexUrl").asString())).path("id").asString()
                        call("/source-repositories/$repository/refresh", "POST")

                        fun request(
                            sourceId: String,
                            operation: String,
                        ): Map<String, Any> {
                            val offer = call("/source-catalog").first { it.path("sourceId").asString() == sourceId }
                            return mapOf(
                                "offerId" to offer.path("id").asString(),
                                "catalogRevision" to offer.path("catalogRevision").asLong(),
                                "operationId" to operation,
                            )
                        }
                        for (sourceId in listOf("en.shared", "pt.shared")) {
                            call("/source-installations", "POST", request(sourceId, "install-$sourceId"))
                            await("install-$sourceId")
                            awaitReady(sourceId)
                        }
                        val hash = installation("en.shared")!!.path("hash").asString()
                        assertEquals(hash, installation("pt.shared")!!.path("hash").asString())
                        assertEquals("Shared en 1.0.0", title("en.shared"))
                        assertEquals("Shared pt 1.0.0", title("pt.shared"))

                        call(
                            "/source-installations/pt.shared/uninstall",
                            "POST",
                            mapOf(
                                "operationId" to "uninstall-pt",
                                "expectedRevision" to installation("pt.shared")!!.path("revision").asString(),
                            ),
                        )
                        await("uninstall-pt")
                        assertEquals(null, installation("pt.shared"))
                        assertEquals("Shared en 1.0.0", title("en.shared"))
                        runner("stop")
                        runner("start")
                        awaitReady("en.shared")
                        assertEquals("Shared en 1.0.0", title("en.shared"))

                        call("/source-installations", "POST", request("pt.shared", "reinstall-pt"))
                        await("reinstall-pt")
                        awaitReady("pt.shared")
                        publish("1.1.0")
                        call("/source-repositories/$repository/refresh", "POST")
                        call(
                            "/source-installations/en.shared/update",
                            "POST",
                            request("en.shared", "update-en") +
                                ("expectedRevision" to installation("en.shared")!!.path("revision").asString()),
                        )
                        await("update-en")
                        awaitReady("en.shared")
                        assertEquals("1.1.0", installation("en.shared")!!.path("version").asString())
                        assertEquals("1.0.0", installation("pt.shared")!!.path("version").asString())
                        assertEquals(hash, installation("pt.shared")!!.path("hash").asString())
                        assertEquals("Shared en 1.1.0", title("en.shared"))
                        assertEquals("Shared pt 1.0.0", title("pt.shared"))
                        runner("stop")
                        runner("start")
                        awaitReady("en.shared")
                        awaitReady("pt.shared")
                        assertEquals("Shared pt 1.0.0", title("pt.shared"))

                        fun post(
                            path: String,
                            body: Map<String, Any>,
                        ): HttpResponse<String> =
                            http.send(
                                HttpRequest
                                    .newBuilder(URI(base + path))
                                    .header("Content-Type", "application/json")
                                    .header("Cookie", TestSessions.cookie(app))
                                    .POST(HttpRequest.BodyPublishers.ofString(requestJson(body)))
                                    .build(),
                                HttpResponse.BodyHandlers.ofString(),
                            )

                        fun revision(sourceId: String) = installation(sourceId)!!.path("revision").asString()

                        // The repository restarted at 1.0.0 with rebuilt bytes: a lower version for en, a new hash for pt.
                        publish("1.0.0", " rebuilt")
                        call("/source-repositories/$repository/refresh", "POST")
                        val installedEn = installation("en.shared")!!
                        assertEquals(0, installedEn.path("updates").size())
                        assertEquals("1.0.0", installedEn.path("reinstallOffer").path("version").asString())
                        val plainUpdate =
                            post(
                                "/source-installations/en.shared/update",
                                request("en.shared", "plain-update") + ("expectedRevision" to revision("en.shared")),
                            )
                        assertTrue(plainUpdate.statusCode() in 400..499, plainUpdate.body())
                        assertTrue(plainUpdate.body().contains("SOURCE_VERSION_NOT_NEWER"), plainUpdate.body())
                        for (sourceId in listOf("en.shared", "pt.shared")) {
                            val before = revision(sourceId)
                            val response =
                                post(
                                    "/source-installations/$sourceId/reinstall",
                                    request(sourceId, "force-$sourceId") + ("expectedRevision" to before),
                                )
                            assertTrue(response.statusCode() in 200..299, response.body())
                            await("force-$sourceId")
                            awaitReady(sourceId)
                            assertEquals("1.0.0", installation(sourceId)!!.path("version").asString())
                            assertTrue(revision(sourceId) != before)
                            assertEquals("Shared ${sourceId.substringBefore('.')} 1.0.0 rebuilt", title(sourceId))
                        }
                        val rebuilt = installation("pt.shared")!!.path("hash").asString()
                        assertTrue(rebuilt != hash)
                        assertEquals(rebuilt, installation("en.shared")!!.path("hash").asString())

                        // The same offer again: a new revision of the same validated package.
                        val sameRevision = revision("pt.shared")
                        post(
                            "/source-installations/pt.shared/reinstall",
                            request("pt.shared", "force-same") + ("expectedRevision" to sameRevision),
                        )
                        await("force-same")
                        awaitReady("pt.shared")
                        assertEquals(rebuilt, installation("pt.shared")!!.path("hash").asString())
                        assertTrue(revision("pt.shared") != sameRevision)

                        // The origin no longer offers pt: nothing to reinstall, and the stale offer is refused.
                        val staleOffer = request("pt.shared", "force-gone")
                        publish("1.0.0", " rebuilt", listOf("en.shared"))
                        call("/source-repositories/$repository/refresh", "POST")
                        assertTrue(installation("pt.shared")!!.path("reinstallOffer").isNull)
                        val gone =
                            post(
                                "/source-installations/pt.shared/reinstall",
                                staleOffer + ("expectedRevision" to revision("pt.shared")),
                            )
                        assertTrue(gone.statusCode() in 400..499, gone.body())
                        assertEquals("Shared pt 1.0.0 rebuilt", title("pt.shared"))
                    }
                }
        } finally {
            TestProcesses.stop(process, "close\n")
        }
    }
}

/** JSON text of a request body built from plain values and test nodes. */
private fun requestJson(value: Any?): String = TestJson.write(requestElement(value))

private fun requestElement(value: Any?): kotlinx.serialization.json.JsonElement =
    when (value) {
        null -> kotlinx.serialization.json.JsonNull
        is JsonNode -> value.element ?: kotlinx.serialization.json.JsonNull
        is Map<*, *> -> kotlinx.serialization.json.JsonObject(value.entries.associate { (k, v) -> k.toString() to requestElement(v) })
        is Iterable<*> -> kotlinx.serialization.json.JsonArray(value.map(::requestElement))
        is String -> kotlinx.serialization.json.JsonPrimitive(value)
        is Number -> kotlinx.serialization.json.JsonPrimitive(value)
        is Boolean -> kotlinx.serialization.json.JsonPrimitive(value)
        else -> error("Unsupported request value ${value.javaClass.name}")
    }
