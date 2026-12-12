package app.mangahappiness.server.routes.images

import app.mangahappiness.application.services.RealTimeImageConversion
import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.image.ImageOrigin
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

class RealTimeConversionApiTest {
    @TempDir
    lateinit var directory: Path

    private val http = HttpClient.newHttpClient()
    private val path = "/api/settings/real-time-conversion"
    private val processors = Runtime.getRuntime().availableProcessors()

    @Test
    fun `only administrators read and save the rules`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            for (role in listOf("curator", "reader")) {
                val created = call(app, "/api/users", admin, "POST", """{"username":"$role","password":"role-password","role":"$role"}""")
                assertEquals(200, created.statusCode(), created.body())
                val cookie = TestSessions.signIn("${app.base}/api", "/auth/login", role, "role-password")
                assertEquals(403, call(app, path, cookie).statusCode())
                assertEquals(403, call(app, path, cookie, "PUT", save("0", 2, "")).statusCode())
            }
            val empty = call(app, path, admin)
            assertEquals(200, empty.statusCode(), empty.body())
            assertEquals("no-store", empty.headers().firstValue("Cache-Control").orElse(""))
            val body = TestJson.readTree(empty.body())
            assertEquals("0", body.path("revision").asString())
            assertEquals(2, body.path("slots").asInt())
            assertEquals(maxOf(1, processors), body.path("maxSlots").asInt())
            assertEquals(0, body.path("rules").size())
        }
    }

    @Test
    fun `saves an ordered list with unused rules, keeps ids and refuses a stale revision`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val rules =
                listOf(
                    rule("""["WEB_READER","READING_API"]""", "ALL", """"format":"JPEG","quality":85,"sourceFormats":["WEBP","AVIF"]"""),
                    rule("""["READING_API"]""", "DOWNLOADED_ONLY", """"format":"PNG","sourceFormats":["AVIF"]"""),
                    rule("""["WEB_READER"]""", "ONLINE_ONLY", """"format":null"""),
                ).joinToString(",")
            val saved = call(app, path, admin, "PUT", save("0", 1, rules))
            assertEquals(200, saved.statusCode(), saved.body())
            assertEquals("no-store", saved.headers().firstValue("Cache-Control").orElse(""))
            val body = TestJson.readTree(saved.body())
            assertEquals("1", body.path("revision").asString())
            assertEquals(1, body.path("slots").asInt())
            val listed = body.path("rules").toList()
            assertEquals(listOf("JPEG", "PNG", null), listed.map { it.path("format").let { f -> if (f.isNull) null else f.asString() } })
            assertEquals(85, listed[0].path("quality").asInt())
            assertTrue(listed[1].path("quality").isNull)
            assertEquals(listOf("AVIF", "WEBP"), listed[0].path("sourceFormats").toList().map { it.asString() })
            assertTrue(listed[2].path("sourceFormats").isNull)
            assertEquals(listOf("WEB_READER", "READING_API"), listed[0].path("consumers").toList().map { it.asString() })
            // The first rule covers every pair, so the ones below it are never used.
            assertEquals(listOf(false, true, true), listed.map { it.path("unused").asBoolean() })
            assertEquals(saved.body(), call(app, path, admin).body())

            val firstId = listed[0].path("id").asString()
            val reordered =
                rule("""["WEB_READER"]""", "ONLINE_ONLY", """"format":null""") + "," +
                    """{"id":"$firstId","enabled":true,"consumers":["WEB_READER","READING_API"],"origin":"ALL",""" +
                    """"format":"JPEG","quality":85,"sourceFormats":["AVIF","WEBP"]}"""
            val second = TestJson.readTree(call(app, path, admin, "PUT", save("1", 1, reordered)).body())
            assertEquals("2", second.path("revision").asString())
            assertEquals(
                firstId,
                second
                    .path("rules")
                    .path(1)
                    .path("id")
                    .asString(),
            )
            assertEquals(
                listed[0].path("revision").asString(),
                second
                    .path("rules")
                    .path(1)
                    .path("revision")
                    .asString(),
            )
            assertEquals(listOf(false, false), second.path("rules").toList().map { it.path("unused").asBoolean() })

            val stale = call(app, path, admin, "PUT", save("1", 2, ""))
            assertEquals(409, stale.statusCode(), stale.body())
            assertEquals("REAL_TIME_CONVERSION_STALE_REVISION", TestJson.readTree(stale.body()).path("code").asString())
            val unknown =
                call(
                    app,
                    path,
                    admin,
                    "PUT",
                    save("2", 2, """{"id":"missing","enabled":true,"consumers":["WEB_READER"],"origin":"ALL","format":null}"""),
                )
            assertEquals(422, unknown.statusCode(), unknown.body())
            assertEquals("REAL_TIME_CONVERSION_UNKNOWN_RULE", TestJson.readTree(unknown.body()).path("code").asString())
            assertEquals("2", TestJson.readTree(call(app, path, admin).body()).path("revision").asString())
        }
    }

    @Test
    fun `refuses invalid rules and limits with typed errors without changing anything`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val before = call(app, path, admin).body()
            val cases =
                mapOf(
                    save("0", 2, rule("[]", "ALL", """"format":null""")) to "EMPTY_CONVERSION_CONSUMERS",
                    save("0", 2, rule("""["WEB_READER"]""", "ALL", """"format":"JPEG","quality":80,"sourceFormats":[]""")) to
                        "EMPTY_IMAGE_SOURCE_FORMATS",
                    save("0", 2, rule("""["WEB_READER"]""", "ALL", """"format":"JPEG","quality":80""")) to "EMPTY_IMAGE_SOURCE_FORMATS",
                    save("0", 2, rule("""["WEB_READER"]""", "ALL", """"format":"WEBP","quality":0,"sourceFormats":["PNG"]""")) to
                        "INVALID_IMAGE_QUALITY",
                    save("0", 2, rule("""["WEB_READER"]""", "ALL", """"format":"JPEG","quality":101,"sourceFormats":["PNG"]""")) to
                        "INVALID_IMAGE_QUALITY",
                    save("0", 2, rule("""["WEB_READER"]""", "ALL", """"format":"GIF","sourceFormats":["PNG"]""")) to "INVALID_IMAGE_FORMAT",
                    save("0", 2, rule("""["WEB_READER"]""", "ALL", """"format":"JPEG","quality":80,"sourceFormats":["BMP"]""")) to
                        "INVALID_IMAGE_SOURCE_FORMATS",
                    save("0", 0, "") to "INVALID_CONVERSION_SLOTS",
                    save("0", processors + 1, "") to "INVALID_CONVERSION_SLOTS",
                )
            for ((request, code) in cases) {
                val refused = call(app, path, admin, "PUT", request)
                assertEquals(422, refused.statusCode(), "$request -> ${refused.body()}")
                assertEquals(code, TestJson.readTree(refused.body()).path("code").asString(), request)
            }
            assertEquals(before, call(app, path, admin).body())
            assertEquals(200, call(app, path, admin, "PUT", save("0", processors, "")).statusCode())
        }
    }

    @Test
    fun `the next image request after a save uses the new rules and limit without a restart`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val conversion = app.components.get<RealTimeImageConversion>()
            assertEquals("", conversion.fingerprint(ImageConsumer.READING_API, ImageOrigin.DOWNLOADED))
            assertEquals(minOf(2, processors), conversion.slotLimit)

            val jpeg = rule("""["READING_API"]""", "ALL", """"format":"JPEG","quality":80,"sourceFormats":["AVIF"]""")
            assertEquals(200, call(app, path, admin, "PUT", save("0", 1, jpeg)).statusCode())
            val first = conversion.fingerprint(ImageConsumer.READING_API, ImageOrigin.DOWNLOADED)
            assertNotEquals("", first)
            assertEquals("", conversion.fingerprint(ImageConsumer.WEB_READER, ImageOrigin.DOWNLOADED))
            assertEquals(1, conversion.slotLimit)

            val webp = rule("""["READING_API"]""", "ALL", """"format":"WEBP","quality":80,"sourceFormats":["AVIF"]""")
            assertEquals(200, call(app, path, admin, "PUT", save("1", processors, webp)).statusCode())
            val second = conversion.fingerprint(ImageConsumer.READING_API, ImageOrigin.DOWNLOADED)
            assertNotEquals("", second)
            assertNotEquals(first, second)
            assertEquals(processors, conversion.slotLimit)

            val disabled = rule("""["READING_API"]""", "ALL", """"format":"WEBP","quality":80,"sourceFormats":["AVIF"]""", enabled = false)
            assertEquals(200, call(app, path, admin, "PUT", save("2", processors, disabled)).statusCode())
            assertEquals("", conversion.fingerprint(ImageConsumer.READING_API, ImageOrigin.DOWNLOADED))
            assertFalse(
                TestJson
                    .readTree(call(app, path, admin).body())
                    .path("rules")
                    .path(0)
                    .path("unused")
                    .asBoolean(),
            )
        }
    }

    private fun rule(
        consumers: String,
        origin: String,
        target: String,
        enabled: Boolean = true,
    ) = """{"enabled":$enabled,"consumers":$consumers,"origin":"$origin",$target}"""

    private fun save(
        revision: String,
        slots: Int,
        rules: String,
    ) = """{"revision":"$revision","slots":$slots,"rules":[$rules]}"""

    private fun call(
        server: TestServer,
        path: String,
        cookie: String,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI(server.base + path)).timeout(Duration.ofSeconds(30)).header("Cookie", cookie)
        if (body != null) request.header("Content-Type", "application/json")
        request.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }
}
