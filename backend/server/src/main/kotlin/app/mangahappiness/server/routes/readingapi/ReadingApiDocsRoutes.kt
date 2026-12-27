package app.mangahappiness.server.routes.readingapi

import app.mangahappiness.server.http.ApiJson
import app.mangahappiness.server.http.CONTENT_SECURITY_POLICY
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.JSON
import app.mangahappiness.server.http.inlineScriptHashes
import app.mangahappiness.server.http.pagePolicy
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.rawHeader
import app.mangahappiness.server.http.respondEmpty
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Properties

/**
 * The public documentation of the reading API: its OpenAPI contract and a Swagger UI page for it,
 * both readable without a key (they hold no library data). The served contract names the server
 * relative to its own address, so "Try it out" calls this server under any proxy prefix; requests
 * made from the page still need a reading API key, typed in "Authorize" and never stored. The page's
 * Swagger UI files are served under `/api/reading/v1/docs/{version}/`, so any proxy that forwards
 * `/api` (the Angular development server included) serves the whole page.
 */
fun Route.readingApiDocsRoutes() {
    val contract: ByteArray =
        run {
            val document = ApiJson.parseToJsonElement(docsResource(DOCS_CONTRACT).decodeToString()) as JsonObject
            val servers =
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("url", "../v1")
                            put("description", "This server")
                        },
                    ),
                )
            val served: JsonElement = JsonObject(document + ("servers" to servers))
            ApiJson.encodeToString(JsonElement.serializer(), served).encodeToByteArray()
        }
    val version = swaggerUiVersion()
    val html = docsResource(DOCS_PAGE).decodeToString().replace("{{swaggerUiVersion}}", version)
    val page: ByteArray = html.encodeToByteArray()
    // The application page policy, also allowing the page's own inline script by the hash of its served text.
    val docsPolicy =
        pagePolicy(inlineScriptHashes(html).also { check(it.isNotEmpty()) { "The reading API docs page has no inline script" } })

    route("/api/reading/v1") {
        get("/openapi.json") {
            call.response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_CACHE)
            call.rawHeader(HttpHeaders.ContentType, JSON)
            call.respondBytes(contract)
        }
        get("/docs") {
            call.response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_CACHE)
            call.response.headers.append(CONTENT_SECURITY_POLICY, docsPolicy)
            call.rawHeader(HttpHeaders.ContentType, "text/html;charset=UTF-8")
            call.respondBytes(page)
        }
        // One of the Swagger UI files the page uses, in the bundled version; anything else is not found.
        get("/docs/{version}/{asset}") {
            val asset = call.pathParameter("asset")
            val type = DOCS_ASSETS[asset]
            if (call.pathParameter("version") != version || type == null) return@get call.respondEmpty(HttpStatusCode.NotFound)
            call.response.headers.append(HttpHeaders.CacheControl, "max-age=31536000, public, immutable")
            call.response.headers.append("X-Content-Type-Options", "nosniff")
            call.rawHeader(HttpHeaders.ContentType, type)
            call.respondBytes(docsResource("$DOCS_WEBJAR/$version/$asset"))
        }
    }
}

private fun docsResource(name: String): ByteArray =
    checkNotNull(object {}.javaClass.classLoader.getResourceAsStream(name)) { "Missing resource $name" }.use { it.readBytes() }

/** The bundled Swagger UI webjar version, so the page addresses its assets without a locator. */
private fun swaggerUiVersion(): String =
    Properties()
        .apply { docsResource(DOCS_SWAGGER_UI).inputStream().use(::load) }
        .getProperty("version")
        .also { require(it.matches(Regex("[0-9][0-9A-Za-z.-]*"))) { "Unexpected Swagger UI version" } }

private const val DOCS_WEBJAR = "META-INF/resources/webjars/swagger-ui"
private val DOCS_ASSETS = mapOf("swagger-ui.css" to "text/css", "swagger-ui-bundle.js" to "text/javascript")
private const val DOCS_CONTRACT = "reading-api/v1/openapi.json"
private const val DOCS_PAGE = "reading-api/v1/docs.html"
private const val DOCS_SWAGGER_UI = "META-INF/maven/org.webjars/swagger-ui/pom.properties"
