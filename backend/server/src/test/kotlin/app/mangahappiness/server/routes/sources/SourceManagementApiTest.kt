package app.mangahappiness.server.routes.sources

import app.mangahappiness.application.services.SourceLifecycleService
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisor
import app.mangahappiness.server.http.JSON
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.session
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.RunnerFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestProcesses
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
import java.util.concurrent.TimeUnit

@Timeout(90)
class SourceManagementApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson

    @Test
    fun `public API installs peer offers exposes waiting operations detaches and migrates the same library entry`() {
        val root = Path.of(System.getProperty("manga.project.root"))
        val control = directory.resolve("control.json")

        fun publish(
            version: String,
            minimumSdk: String? = null,
        ) = Files.writeString(
            control,
            requestJson(
                mapOf(
                    "sources" to
                        listOf<Map<String, Any>>(
                            buildMap {
                                put("id", "test.package")
                                put("version", version)
                                if (minimumSdk != null) put("minimumSdk", minimumSdk)
                            },
                            mapOf("id" to "second.source", "version" to "1.0.0", "minimumSdk" to "1.1.0"),
                            mapOf("id" to "bad.source", "version" to "1.0.0", "manifestVersion" to 2),
                        ),
                ),
            ),
        )
        publish("1.0.0")
        val process =
            ProcessBuilder(
                "node",
                root.resolve("packages/extractor-runner/test/kotlin-packages-fixture.mjs").toString(),
            ).directory(root.toFile())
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
                    HttpClient.newHttpClient().use { http ->
                        val base = "${app.base}/api"

                        fun response(
                            path: String,
                            method: String = "GET",
                            body: Any? = null,
                        ): HttpResponse<String> =
                            http.send(
                                HttpRequest
                                    .newBuilder(
                                        URI(base + path),
                                    ).timeout(Duration.ofSeconds(15))
                                    .header("Content-Type", "application/json")
                                    .header("Cookie", TestSessions.cookie(app))
                                    .method(
                                        method,
                                        if (body ==
                                            null
                                        ) {
                                            HttpRequest.BodyPublishers.noBody()
                                        } else {
                                            HttpRequest.BodyPublishers.ofString(requestJson(body))
                                        },
                                    ).build(),
                                HttpResponse.BodyHandlers.ofString(),
                            )

                        fun call(
                            path: String,
                            method: String = "GET",
                            body: Any? = null,
                        ): JsonNode {
                            val result = response(path, method, body)
                            check(result.statusCode() in 200..299) { "${result.statusCode()} $path ${result.body()}" }
                            assertFalse(result.body().contains("source-session-secret"))
                            assertFalse(result.body().contains("\"reference\""))
                            return if (result.body().isBlank()) json.readTree("{}") else json.readTree(result.body())
                        }
                        val lifecycle = app.get(SourceLifecycleService::class.java)
                        val supervisor = app.get(RunnerSupervisor::class.java)

                        // A runner that cannot start: its process exits before the handshake while the outage file exists.
                        fun runner(command: String) {
                            when (command) {
                                "stop" -> {
                                    Files.writeString(RunnerFixture.outage(directory), "down")
                                    supervisor.restart()
                                }

                                else -> {
                                    Files.deleteIfExists(RunnerFixture.outage(directory))
                                }
                            }
                        }

                        fun await(
                            id: String,
                            phase: String = "SUCCEEDED",
                        ) {
                            repeat(100) {
                                lifecycle.reconcile()
                                val operation = call("/source-operations/$id")
                                if (operation.path("phase").asString() == phase) return
                                check(operation.path("phase").asString() !in setOf("FAILED", "CANCELLED")) { operation.toString() }
                                Thread.sleep(10)
                            }
                            error("Lifecycle did not reach $phase")
                        }

                        fun awaitReady(sourceId: String) {
                            repeat(100) {
                                lifecycle.reconcile()
                                val value = call("/source-installations").first { it.path("sourceId").asString() == sourceId }
                                if (value.path("status").asString() == "READY") return
                                check(value.path("status").asString() != "INCOMPATIBLE") { value.path("errorCode").asString() }
                                Thread.sleep(20)
                            }
                            error("Source execution did not become ready")
                        }
                        assertEquals(0, call("/sources").size())
                        // Listing the sources wakes the runner in the background. It must be up, and its SDK version known,
                        // before the outages below, which would otherwise meet its start.
                        supervisor.ready()
                        assertEquals(0, call("/source-repositories").size())
                        val origin = startup.path("indexUrl").asString()
                        Files.writeString(control, """{"unavailable":true}""")
                        val unavailable =
                            response("/source-repositories/test", "POST", mapOf("url" to origin, "headers" to emptyList<Any>()))
                        assertEquals(422, unavailable.statusCode())
                        val diagnostic = json.readTree(unavailable.body())
                        assertEquals("REPOSITORY_UNREACHABLE", diagnostic.path("code").asString())
                        assertTrue(diagnostic.path("message").asString().contains("repository"))
                        assertEquals(503, diagnostic.path("httpStatus").asInt())
                        val invalidUrl = response("/source-repositories/test", "POST", mapOf("url" to "not a URL"))
                        assertEquals(422, invalidUrl.statusCode())
                        assertEquals("INVALID_REPOSITORY_CONFIGURATION", json.readTree(invalidUrl.body()).path("code").asString())
                        val missing =
                            response(
                                "/source-repositories/test",
                                "POST",
                                mapOf("url" to origin.replace("/index.json", "/missing.json")),
                            )
                        assertEquals(422, missing.statusCode())
                        val notFound = json.readTree(missing.body())
                        assertEquals("REPOSITORY_INDEX_NOT_FOUND", notFound.path("code").asString())
                        assertEquals(404, notFound.path("httpStatus").asInt())
                        assertTrue(notFound.path("message").asString().contains("private"))
                        val denied =
                            response(
                                "/source-repositories/test",
                                "POST",
                                mapOf("url" to origin.replace("/index.json", "/private/index.json")),
                            )
                        assertEquals(422, denied.statusCode())
                        assertEquals("REPOSITORY_ACCESS_DENIED", json.readTree(denied.body()).path("code").asString())
                        assertEquals(403, json.readTree(denied.body()).path("httpStatus").asInt())
                        Files.writeString(control, """{"invalidIndex":true}""")
                        val malformed = response("/source-repositories/test", "POST", mapOf("url" to origin))
                        assertEquals(422, malformed.statusCode())
                        assertEquals("INVALID_REPOSITORY_INDEX", json.readTree(malformed.body()).path("code").asString())
                        assertFalse(malformed.body().contains("<html>"))
                        publish("1.0.0")
                        assertEquals(
                            3,
                            call(
                                "/source-repositories/test",
                                "POST",
                                mapOf("url" to origin, "headers" to emptyList<Any>()),
                            ).path("extensionCount").asInt(),
                        )
                        assertEquals(0, call("/source-repositories").size())
                        assertEquals(0, call("/source-installations").size())
                        val a = call("/source-repositories", "POST", mapOf("url" to origin)).path("id").asString()
                        val b = call("/source-repositories", "POST", mapOf("url" to "$origin?peer=b")).path("id").asString()
                        assertEquals(a, call("/source-repositories", "POST", mapOf("url" to origin)).path("id").asString())
                        for (id in listOf(a, b)) call("/source-repositories/$id/refresh", "POST")

                        fun offer(
                            repository: String,
                            source: String,
                        ) = call("/source-catalog").first {
                            it.path("repositoryId").asString() ==
                                repository &&
                                it.path("sourceId").asString() == source
                        }

                        fun requestOffer(
                            value: JsonNode,
                            operation: String,
                        ) = mapOf(
                            "offerId" to value.path("id").asString(),
                            "catalogRevision" to value.path("catalogRevision").asLong(),
                            "operationId" to operation,
                        )
                        assertEquals(
                            422,
                            response("/source-installations", "POST", requestOffer(offer(a, "bad.source"), "incompatible")).statusCode(),
                        )
                        publish("1.0.0", "999.0.0")
                        call("/source-repositories/$a/refresh", "POST")
                        val incompatible = offer(a, "test.package")
                        assertFalse(incompatible.path("compatible").asBoolean())
                        assertEquals("SOURCE_NEEDS_NEWER_APP", incompatible.path("compatibilityError").asString())
                        val rejectedInstall =
                            response("/source-installations", "POST", requestOffer(incompatible, "needs-newer-sdk"))
                        assertEquals(422, rejectedInstall.statusCode())
                        assertEquals("SOURCE_NEEDS_NEWER_APP", json.readTree(rejectedInstall.body()).path("code").asString())
                        assertEquals(0, call("/source-installations").size())
                        publish("1.0.0")
                        call("/source-repositories/$a/refresh", "POST")
                        val first = offer(a, "test.package")
                        runner("stop")
                        call("/source-installations", "POST", requestOffer(first, "install-first"))
                        await("install-first")
                        val pending = call("/source-installations").single()
                        assertEquals("PENDING", pending.path("status").asString())
                        assertEquals(origin, pending.path("originUrl").asString())
                        assertEquals(0, call("/sources").size())
                        assertTrue(response("/catalog/test.package/search", "POST", mapOf("query" to "Title")).statusCode() >= 400)
                        Files.writeString(control, """{"unavailable":true,"corrupt":true}""")
                        runner("start")
                        awaitReady("test.package")
                        assertEquals(pending.path("revision"), call("/source-installations").single().path("revision"))
                        runner("stop")
                        // A runner that is stopped or cannot start never makes a verified installation pending again.
                        assertEquals("READY", call("/source-installations").single().path("status").asString())
                        runner("start")
                        awaitReady("test.package")
                        publish("1.0.0")
                        assertEquals(
                            409,
                            response("/source-installations", "POST", requestOffer(offer(b, "test.package"), "conflict")).statusCode(),
                        )
                        call("/source-installations", "POST", requestOffer(offer(a, "second.source"), "install-second"))
                        await("install-second")
                        awaitReady("second.source")
                        val registered = call("/source-repositories").first { it.path("id").asString() == a }
                        assertEquals("Controlled source repository", registered.path("name").asString())
                        val conflictUrl =
                            response(
                                "/source-repositories/$a",
                                "PUT",
                                mapOf(
                                    "url" to "$origin?peer=b",
                                    "headers" to emptyList<Any>(),
                                    "expectedRevision" to registered.path("revision").asLong(),
                                ),
                            )
                        assertEquals(409, conflictUrl.statusCode())
                        assertEquals("REPOSITORY_URL_CONFLICT", json.readTree(conflictUrl.body()).path("code").asString())
                        call(
                            "/source-repositories/$a",
                            "PUT",
                            mapOf(
                                "url" to "$origin?relocated=1",
                                "headers" to emptyList<Any>(),
                                "expectedRevision" to registered.path("revision").asLong(),
                            ),
                        )
                        val staleEdit =
                            response(
                                "/source-repositories/$a",
                                "PUT",
                                mapOf(
                                    "url" to origin,
                                    "headers" to emptyList<Any>(),
                                    "expectedRevision" to registered.path("revision").asLong(),
                                ),
                            )
                        assertEquals(409, staleEdit.statusCode())
                        call("/source-repositories/$a/refresh", "POST")
                        assertEquals(
                            origin,
                            call(
                                "/source-installations",
                            ).first { it.path("sourceId").asString() == "test.package" }.path("originUrl").asString(),
                        )
                        call("/catalog/test.package/search", "POST", mapOf("query" to "Title"))
                        val upstream = "18446744073709551615"
                        val saved = call("/library/test.package/$upstream", "PUT")
                        val libraryId = saved.path("manga").path("libraryId").asString()
                        assertTrue(libraryId.matches(Regex("mh-[0-7][0-9A-HJKMNP-TV-Z]{25}")))
                        val revision =
                            call(
                                "/source-installations",
                            ).first { it.path("sourceId").asString() == "test.package" }.path("revision").asString()
                        val queue = app.get(QueueStore::class.java)
                        queue.submit(
                            DownloadJob(
                                "paused",
                                "test.package",
                                upstream,
                                "chapter",
                                "Title",
                                "Chapter",
                                SourceReference("test.package", "chapter", "{}"),
                                OutputOptions(false, false, 100),
                                status = JobStatus.PAUSED,
                                createdAt = 1,
                                updatedAt = 1,
                                sourceRevision = revision,
                            ),
                        )
                        publish("1.2.0", "999.0.0")
                        call("/source-repositories/$a/refresh", "POST")

                        fun currentInstallation() = call("/source-installations").first { it.path("sourceId").asString() == "test.package" }
                        val incompatibleUpdate = currentInstallation().path("updates").path(0)
                        assertFalse(incompatibleUpdate.path("compatible").asBoolean())
                        assertEquals("SOURCE_NEEDS_NEWER_APP", incompatibleUpdate.path("compatibilityError").asString())
                        val rejectedUpdate =
                            response(
                                "/source-installations/test.package/update",
                                "POST",
                                requestOffer(incompatibleUpdate, "update-needs-newer-sdk") + ("expectedRevision" to revision),
                            )
                        assertEquals(422, rejectedUpdate.statusCode())
                        assertEquals("SOURCE_NEEDS_NEWER_APP", json.readTree(rejectedUpdate.body()).path("code").asString())
                        assertEquals(revision, currentInstallation().path("revision").asString())
                        publish("1.1.0")
                        call("/source-repositories/$a/refresh", "POST")
                        val update = offer(a, "test.package")
                        call(
                            "/source-installations/test.package/update",
                            "POST",
                            requestOffer(update, "update") + ("expectedRevision" to revision),
                        )
                        await("update", "WAITING_FOR_DOWNLOADS")
                        val busyRepository = call("/source-repositories").first { it.path("id").asString() == a }
                        val busyEdit =
                            response(
                                "/source-repositories/$a",
                                "PUT",
                                mapOf(
                                    "url" to "$origin?busy=1",
                                    "headers" to emptyList<Any>(),
                                    "expectedRevision" to busyRepository.path("revision").asLong(),
                                ),
                            )
                        assertEquals(409, busyEdit.statusCode())
                        assertEquals("REPOSITORY_IN_USE", json.readTree(busyEdit.body()).path("code").asString())
                        assertEquals(
                            "paused",
                            call("/source-operations/update")
                                .path("blockers")
                                .path(0)
                                .path("id")
                                .asString(),
                        )
                        val waiting = call("/source-operations/update")
                        call("/source-operations/update/cancel", "POST", mapOf("expectedRevision" to waiting.path("revision").asLong()))
                        repeat(30) {
                            lifecycle.reconcile()
                            if (lifecycle.operation("update").phase.name != "CANCELLED") Thread.sleep(10)
                        }
                        assertEquals("CANCELLED", call("/source-operations/update").path("phase").asString())
                        assertEquals(JobStatus.PAUSED, queue.job("paused")!!.status)
                        call(
                            "/source-installations/test.package/uninstall",
                            "POST",
                            mapOf(
                                "operationId" to "uninstall",
                                "expectedRevision" to revision,
                            ),
                        )
                        await("uninstall")
                        assertEquals(JobStatus.CANCELLED, queue.job("paused")!!.status)
                        val detached = call("/library/entries/$libraryId")
                        assertEquals("unknown", detached.path("manga").path("sourceId").asString())
                        assertEquals(
                            libraryId,
                            call("/library/resolve?source=obsolete&id=$libraryId").path("manga").path("libraryId").asString(),
                        )
                        val bindingRevision = detached.path("manga").path("bindingRevision").asLong()
                        val migration =
                            call(
                                "/catalog/second.source/search",
                                "POST",
                                mapOf(
                                    "query" to "Editable title",
                                    "page" to 1,
                                    "requestId" to "migration",
                                ),
                            )
                        assertEquals(detached, call("/library/entries/$libraryId"))
                        val migrated =
                            call(
                                "/library/entries/$libraryId/migration/confirm",
                                "POST",
                                mapOf(
                                    "expectedBindingRevision" to bindingRevision,
                                    "sourceId" to "second.source",
                                    "mangaId" to
                                        migration
                                            .path("items")
                                            .path(0)
                                            .path("id")
                                            .asString(),
                                ),
                            )
                        assertEquals("second.source", migrated.path("manga").path("sourceId").asString())
                        assertEquals(libraryId, migrated.path("manga").path("libraryId").asString())
                        assertEquals(saved.path("addedAt").asLong(), migrated.path("addedAt").asLong())
                        assertEquals("test.package", queue.job("paused")!!.sourceId)
                        assertEquals(libraryId, call("/downloads/paused").path("libraryId").asString())
                        assertEquals("second.source", call("/downloads/paused").path("librarySourceId").asString())
                        call("/library/entries/$libraryId", "DELETE")
                        assertEquals(404, response("/library/resolve?source=test.package&id=$libraryId").statusCode())
                        assertEquals(404, response("/downloads/paused").statusCode())
                        process.outputStream.write("close\n".toByteArray())
                        process.outputStream.flush()
                        assertTrue(process.waitFor(5, TimeUnit.SECONDS))
                        val offline = response("/source-repositories/test", "POST", mapOf("url" to origin))
                        assertEquals(422, offline.statusCode())
                        assertEquals("REPOSITORY_UNREACHABLE", json.readTree(offline.body()).path("code").asString())
                        val local =
                            Files
                                .writeString(
                                    directory.resolve("offline-index.json"),
                                    """{"indexVersion":1,"name":"Offline fixture","sources":[]}""",
                                ).toUri()
                                .toString()
                        assertEquals(0, call("/source-repositories/test", "POST", mapOf("url" to local)).path("extensionCount").asInt())
                        val localRepository = call("/source-repositories", "POST", mapOf("url" to local))
                        val id = localRepository.path("id").asString()
                        assertEquals("Offline fixture", call("/source-repositories/$id/refresh", "POST").path("name").asString())
                        assertEquals("Offline fixture", call("/source-repositories/$id/index").path("name").asString())
                        val editable = response("/source-repositories/$id/authentication")
                        assertEquals("no-store", editable.headers().firstValue("cache-control").orElse(""))
                        assertTrue(json.readTree(editable.body()).path("headers").isEmpty())
                        assertEquals(204, response("/source-repositories/$id", "DELETE").statusCode())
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
