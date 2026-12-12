package app.mangahappiness.server.routes.readingapi

import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.server.http.JSON
import app.mangahappiness.server.http.components
import app.mangahappiness.server.main
import app.mangahappiness.server.security.RouteAuthentication
import app.mangahappiness.server.security.RoutePolicy
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import io.github.optimumcode.json.schema.JsonSchema
import io.github.optimumcode.json.schema.JsonSchemaLoader
import io.github.optimumcode.json.schema.SchemaType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.time.Duration

/**
 * The published reading API contract (`reading-api/v1/openapi.json` in the server resources) is a valid OpenAPI 3.1
 * document that describes exactly the routes the backend serves with `X-API-Key`, and the Kotlin
 * API, reading a test library, answers every documented status with the documented media type and
 * body schema. Schemas are checked with the JSON Schema validator the backend already uses for the runner contract.
 */
@Timeout(180)
class ReadingApiContractTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson
    private val http = HttpClient.newHttpClient()
    private val document: JsonNode =
        json.readTree(Files.readString(Path.of(System.getProperty("manga.project.root")).resolve(CONTRACT)))
    private val loader = JsonSchemaLoader.create().registerWellKnown(SchemaType.DRAFT_2020_12)

    /**
     * The schema at [pointer] inside the document, with references resolved within the document. The
     * validator resolves references only inside schema keywords, so the component schemas become the
     * `$defs` of a root schema and their references follow them.
     */
    private fun schema(pointer: String): JsonSchema {
        val schemas = document.path("components").path("schemas").element as JsonObject
        val root = JsonObject(mapOf("\$defs" to localReferences(schemas), "\$ref" to JsonPrimitive(localReference(pointer))))
        return loader.fromJsonElement(root, SchemaType.DRAFT_2020_12)
    }

    private fun localReference(pointer: String): String = pointer.replace("#/components/schemas/", "#/\$defs/")

    private fun localReferences(element: JsonElement): JsonElement =
        when (element) {
            is JsonObject -> {
                JsonObject(
                    element.mapValues { (name, value) ->
                        if (name == "\$ref" && value is JsonPrimitive && value.isString) {
                            JsonPrimitive(localReference(value.content))
                        } else {
                            localReferences(value)
                        }
                    },
                )
            }

            is JsonArray -> {
                JsonArray(element.map(::localReferences))
            }

            else -> {
                element
            }
        }

    /** The JSON Schema 2020-12 meta-schema. */
    private val meta: JsonSchema =
        loader.fromDefinition(
            """{"${'$'}ref":"https://json-schema.org/draft/2020-12/schema"}""",
            SchemaType.DRAFT_2020_12,
        )

    private fun JsonSchema.errors(value: JsonNode): List<ValidationErrorText> {
        val errors = mutableListOf<ValidationErrorText>()
        validate(checkNotNull(value.element) { "missing value" }) {
            errors +=
                ValidationErrorText("${it.objectPath} ${it.schemaPath}: ${it.message}")
        }
        return errors
    }

    private data class ValidationErrorText(
        val message: String,
    ) {
        override fun toString() = message
    }

    private fun violations(
        pointer: String,
        value: JsonNode,
    ): List<String> = schema(pointer).errors(value).map { it.message }

    /** Follows a local `$ref` (several in a row) to the node it names. */
    private fun resolve(node: JsonNode): JsonNode {
        var current = node
        repeat(8) {
            val reference = current.path("\$ref").takeIf { it.isTextual }?.asString() ?: return current
            require(reference.startsWith("#/")) { "Only local references are allowed: $reference" }
            current = document.at(reference.removePrefix("#"))
            check(!current.isMissingNode) { "Unresolved reference $reference" }
        }
        error("Reference chain too long")
    }

    private fun operations(): Map<String, Pair<String, JsonNode>> =
        document
            .path("paths")
            .properties()
            .flatMap { (path, item) ->
                item.properties().map { (method, operation) ->
                    assertEquals("get", method, "the reading API is read-only: $method $path")
                    operation.path("operationId").asString() to (path to operation)
                }
            }.toMap()

    private fun references(node: JsonNode): List<String> =
        when {
            node.isObject -> {
                node.properties().flatMap { (name, value) ->
                    if (name == "\$ref" && value.isTextual) listOf(value.asString()) else references(value)
                }
            }

            node.isArray -> {
                (0 until node.size()).flatMap { references(node.path(it)) }
            }

            else -> {
                emptyList()
            }
        }

    private companion object {
        const val CONTRACT = "backend/server/src/main/resources/reading-api/v1/openapi.json"
    }

    @Test
    fun `the published document is a valid OpenAPI 3_1 description of exactly the key-authenticated routes`() {
        assertEquals("3.1.0", document.path("openapi").asString())
        assertEquals("1.0.0", document.path("info").path("version").asString())
        assertTrue(
            document
                .path("info")
                .path("title")
                .asString()
                .isNotBlank(),
        )
        assertTrue(
            document
                .path("servers")
                .path(0)
                .path("url")
                .asString()
                .endsWith("/api/reading/v1"),
        )
        val scheme = document.path("components").path("securitySchemes").path("readingApiKey")
        assertEquals(listOf("apiKey", "header", "X-API-Key"), listOf("type", "in", "name").map { scheme.path(it).asString() })
        assertTrue(document.path("security").path(0).has("readingApiKey"))

        // Every reference resolves inside the document; operation ids are unique.
        references(document).forEach { assertNotNull(resolve(JsonNode(JsonObject(mapOf("\$ref" to JsonPrimitive(it))))), it) }
        val operations = operations()
        assertEquals(operations.size, document.path("paths").properties().sumOf { it.value.size() })

        // Every schema is a valid JSON Schema 2020-12 schema, and every example matches its schema.
        document.path("components").path("schemas").properties().forEach { (name, value) ->
            assertEquals(emptyList<Any>(), meta.errors(value).map { it.message }, name)
            schema("#/components/schemas/$name")
        }
        var examples = 0
        for ((id, entry) in operations) {
            val operation = entry.second
            assertTrue(operation.path("summary").asString().isNotBlank(), id)
            assertTrue(operation.path("responses").has("200"), id)
            assertTrue(operation.path("responses").has("401"), "$id documents the key failure")
            operation.path("parameters").forEach { parameter ->
                assertEquals(emptyList<Any>(), meta.errors(resolve(parameter).path("schema")).map { it.message }, id)
            }
            operation.path("responses").properties().forEach { (status, value) ->
                val response = resolve(value)
                assertTrue(response.path("description").asString().isNotBlank(), "$id $status")
                assertTrue(response.path("content").size() > 0, "$id $status has content")
                response.path("content").properties().forEach { (media, content) ->
                    content.path("examples").properties().forEach { (name, example) ->
                        val pointer = content.path("schema").path("\$ref").asString()
                        assertEquals(emptyList<String>(), violations(pointer, resolve(example).path("value")), "$id $status $media $name")
                        examples++
                    }
                }
            }
        }
        assertTrue(examples >= operations.size, "examples of navigation and reading")
        // The validator is not vacuous: wrong shapes and absolute links are rejected.
        assertTrue(violations("#/components/schemas/MangaPage", json.readTree("""{"items":5,"page":0}""")).isNotEmpty())
        assertTrue(violations("#/components/schemas/Link", json.readTree("\"/api/reading/v1/manga\"")).isNotEmpty())
        assertTrue(violations("#/components/schemas/Link", json.readTree("\"https://elsewhere.example/x\"")).isNotEmpty())
        assertTrue(violations("#/components/schemas/Error", json.readTree("""{"code":"SOMETHING_ELSE"}""")).isNotEmpty())
        assertEquals(emptyList<String>(), violations("#/components/schemas/Link", json.readTree("\"manga/lib-1/cover?v=1\"")))

        // The documented routes are exactly the routes that authenticate with a reading key.
        val documented =
            document
                .path("paths")
                .properties()
                .map { "GET " + RoutePolicy.normalize("/api/reading/v1" + it.key) }
                .toSet()
        val declared =
            RoutePolicy.rules
                .filter { it.authentication == RouteAuthentication.API_KEY }
                .map { "${it.method} ${RoutePolicy.normalize(it.pattern)}" }
                .toSet()
        assertEquals(declared, documented)
    }

    @Test
    fun `the Kotlin API answers every documented status, media type and body for a test library`() {
        val downloads = Files.createDirectories(directory.resolve("downloads")).toRealPath(NOFOLLOW_LINKS)
        TestServer
            .start(
                directory,
                properties =
                    mapOf(
                        "manga.data-directory" to directory.resolve("business").toString(),
                        "manga.download-directory" to downloads.toString(),
                        "manga.scheduler-enabled" to "false",
                    ),
            ).use { app -> exercise(app, downloads) }
    }

    /** The server publishes this contract and a Swagger UI page for it, without a key. */
    private fun documentation(base: URI) {
        fun get(link: URI) = http.send(HttpRequest.newBuilder(link).GET().build(), HttpResponse.BodyHandlers.ofString())

        val served = get(base.resolve("openapi.json"))
        assertEquals(200, served.statusCode())
        assertTrue(
            served
                .headers()
                .firstValue("Content-Type")
                .orElse("")
                .startsWith("application/json"),
        )
        val contract = json.readTree(served.body())
        // The page list explains that served types and the version follow the server's conversion rules.
        val listPages =
            contract
                .path("paths")
                .path("/chapters/{chapterId}/pages")
                .path("get")
                .path("description")
                .asString()
        assertTrue(listPages.contains("conversion configured on the server"), listPages)
        val pageList =
            contract
                .path("components")
                .path("schemas")
                .path("PageList")
                .path("properties")
        assertTrue(
            pageList
                .path("version")
                .path("description")
                .asString()
                .contains("conversion rules"),
        )
        val pageSchema =
            contract
                .path("components")
                .path("schemas")
                .path("Page")
                .path("properties")
        assertTrue(
            pageSchema
                .path("contentType")
                .path("description")
                .asString()
                .contains("conversion configured on the server"),
        )
        // Relative to the contract's own address, so "Try it out" reaches this server under any prefix.
        val server =
            contract
                .path("servers")
                .path(0)
                .path("url")
                .asString()
        assertEquals(base.toString().removeSuffix("/"), base.resolve("openapi.json").resolve(server).toString())
        assertEquals(
            JsonObject(document.element as JsonObject - "servers"),
            JsonObject(contract.element as JsonObject - "servers"),
        )

        val page = get(base.resolve("docs"))
        assertEquals(200, page.statusCode())
        assertTrue(
            page
                .headers()
                .firstValue("Content-Type")
                .orElse("")
                .startsWith("text/html"),
        )
        assertTrue(page.body().contains("url: 'openapi.json'"))
        val assets = Regex("""(?:href|src)="([^"]+)"""").findAll(page.body()).map { it.groupValues[1] }.toList()
        assertEquals(2, assets.size)
        for (asset in assets) {
            assertTrue(!asset.contains("{{"), asset)
            // Under /api/reading/v1, so a proxy that forwards /api serves the whole page.
            val link = base.resolve("docs").resolve(asset)
            assertTrue(link.path.startsWith("/api/reading/v1/docs/"), asset)
            val response = get(link)
            assertEquals(200, response.statusCode(), asset)
            assertTrue(
                response
                    .headers()
                    .firstValue("Content-Type")
                    .orElse("")
                    .matches(Regex("text/(css|javascript).*")),
                asset,
            )
            assertTrue(response.body().length > 1000, asset)
        }
        val css = base.resolve("docs").resolve(assets.first { it.endsWith(".css") })
        assertEquals(404, get(base.resolve(css.path.replace("swagger-ui.css", "index.html"))).statusCode())
        assertEquals(404, get(base.resolve(css.path.replaceAfter("/docs/", "0.0.0/swagger-ui.css"))).statusCode())
    }

    private fun exercise(
        app: TestServer,
        downloads: Path,
    ) {
        val origin = "http://127.0.0.1:${app.port}"
        val admin = TestSessions.signIn("$origin/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
        val created =
            http.send(
                HttpRequest
                    .newBuilder(URI("$origin/api/me/reading-api-keys"))
                    .header("Cookie", admin)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("""{"name":"Contract"}"""))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        val key = json.readTree(created.body()).path("secret").asString()
        val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
        val work = seed.library.add(seed.snapshot("Work", "manga", listOf("ch2" to "2", "ch1" to "1")))
        val empty = seed.library.add(seed.snapshot("Empty", "empty", emptyList()))
        val owner =
            app
                .get(UserStore::class.java)
                .users()
                .single()
                .id
        app.get(PersonalLibraryStore::class.java).add(owner, setOf(work.libraryId, empty.libraryId))
        app
            .get(LibraryCoverStore::class.java)
            .save(work.libraryId, work.bindingRevision, "image/png", ReadingLibraryFixture.png(8, 8), null)
        seed.complete("job-1", "ch1", cbz = false)
        seed.complete("job-2", "ch2", cbz = true)

        val base = URI("$origin/api/reading/v1/")
        documentation(base)
        val operations = operations()
        val covered = mutableSetOf<String>()

        /** Calls [link] (relative to the API base) and checks the answer against [operationId] and [status]. */
        fun check(
            operationId: String,
            status: Int,
            link: String,
            withKey: Boolean = true,
        ): JsonNode? {
            val builder = HttpRequest.newBuilder(base.resolve(link)).timeout(Duration.ofSeconds(30)).GET()
            if (withKey) builder.header("X-API-Key", key)
            val response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
            assertEquals(status, response.statusCode(), "$operationId $link")
            val (template, operation) = checkNotNull(operations[operationId]) { operationId }
            val documented = resolve(operation.path("responses").path(status.toString()))
            assertTrue(!documented.isMissingNode, "$operationId documents $status")
            val media =
                response
                    .headers()
                    .firstValue("Content-Type")
                    .orElse("")
                    .substringBefore(';')
                    .trim()
            val content = documented.path("content").path(media)
            assertTrue(!content.isMissingNode, "$operationId $status answers a documented media type, not $media")
            assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""), "$operationId $status")
            covered += "$operationId $status"
            assertTrue(template.isNotEmpty())
            if (media != "application/json") {
                assertTrue(response.body().isNotEmpty())
                assertEquals("nosniff", response.headers().firstValue("X-Content-Type-Options").orElse(""))
                return null
            }
            val body = json.readTree(response.body())
            assertEquals(emptyList<String>(), violations(content.path("schema").path("\$ref").asString(), body), "$operationId $status")
            return body
        }

        val page = checkNotNull(check("listManga", 200, "manga?size=1"))
        check("listManga", 200, "manga?q=work&page=1")
        check("listManga", 400, "manga?page=0")
        check("listManga", 401, "manga", withKey = false)
        val summary = page.path("items").path(0)
        assertEquals(empty.libraryId, summary.path("id").asString())
        val details = checkNotNull(check("getManga", 200, "manga/${work.libraryId}"))
        check("getManga", 200, summary.path("url").asString())
        check("getManga", 401, "manga/${work.libraryId}", withKey = false)
        check("getManga", 404, "manga/lib-unknown")
        check("getMangaCover", 200, details.path("coverUrl").asString())
        check("getMangaCover", 401, details.path("coverUrl").asString(), withKey = false)
        check("getMangaCover", 404, "manga/${empty.libraryId}/cover")
        val chapters = checkNotNull(check("listChapters", 200, details.path("chaptersUrl").asString()))
        check("listChapters", 200, "manga/${empty.libraryId}/chapters")
        check("listChapters", 401, details.path("chaptersUrl").asString(), withKey = false)
        check("listChapters", 404, "manga/lib-unknown/chapters")
        val pagesUrl =
            chapters
                .path("items")
                .path(0)
                .path("pagesUrl")
                .asString()
        val pages = checkNotNull(check("listPages", 200, pagesUrl))
        check(
            "listPages",
            200,
            chapters
                .path("items")
                .path(1)
                .path("pagesUrl")
                .asString(),
        )
        check("listPages", 401, pagesUrl, withKey = false)
        check("listPages", 404, "chapters/cunknown/pages")
        val image =
            pages
                .path("pages")
                .path(0)
                .path("url")
                .asString()
        check("getPage", 200, image)
        check("getPage", 401, image, withKey = false)
        check("getPage", 404, "$pagesUrl/nonsense")
        seed.complete("job-3", "ch1", cbz = false, seed = 5)
        check("getPage", 410, image)

        val documented =
            operations
                .flatMap { (id, entry) ->
                    entry.second
                        .path("responses")
                        .properties()
                        .map { "$id ${it.key}" }
                }.toSet()
        assertEquals(documented, covered)
    }
}
