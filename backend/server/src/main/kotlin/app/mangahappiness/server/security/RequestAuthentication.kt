package app.mangahappiness.server.security

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.domain.models.apikey.ReadingApiKeyScope
import app.mangahappiness.server.http.ApiError
import app.mangahappiness.server.http.ApiJson
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.ReadingClientKey
import app.mangahappiness.server.http.SessionKey
import app.mangahappiness.server.http.applicationSegments
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.clientAddress
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.rawHeader
import app.mangahappiness.server.http.readingClient
import app.mangahappiness.server.http.session
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.request.httpMethod
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import java.net.URI
import java.util.Base64

/**
 * Authenticates every `/api` request and applies [RoutePolicy], before routing, to the path segments
 * routing itself compares, so no spelling of a path skips its rule. An `/api` request no rule
 * declares answers `404` (`405` for a declared path and another method). While no user
 * exists only public routes answer, everything else is `409 SETUP_REQUIRED`. Session routes accept
 * only the session cookie, reading API routes only the [API_KEY_HEADER] and OPDS routes only HTTP
 * Basic with the user [OPDS_USER] and a key with the OPDS scope as the password (the cookie is ignored
 * there and never renewed or cleared). While "Permitir OPDS" is off, OPDS routes answer an empty 404
 * before looking at credentials; an OPDS `401` carries a Basic challenge so clients ask for the key.
 * Missing or invalid credentials are `401 UNAUTHENTICATED` and
 * insufficient roles `403 FORBIDDEN`. Unsafe methods with a cross-origin `Origin` header are
 * refused, which with `SameSite=Strict` is the CSRF defense. The resolved session and reading
 * client are call attributes ([session], [readingClient]). The key and the `Authorization` header are
 * never logged.
 */
object RequestAuthentication {
    const val API_KEY_HEADER = "X-API-Key"
    const val OPDS_USER = "opds"
    const val OPDS_CHALLENGE = "Basic realm=\"Manga Happiness OPDS\", charset=\"UTF-8\""
    private val SAFE_METHODS = setOf("GET", "HEAD", "OPTIONS", "TRACE")

    /** The rejection body type kept from the servlet filter that preceded this plugin. */
    private const val REJECTION_TYPE = "application/json;charset=ISO-8859-1"

    val plugin =
        createApplicationPlugin("RequestAuthentication") {
            val components = application.components
            val cookies = SessionCookies(components.publicUrl, components.basePath.cookiePath)
            val publicOrigin =
                runCatching { URI(components.publicUrl).let { "${it.scheme}://${it.authority}".lowercase() } }.getOrNull()

            fun sameOrigin(call: ApplicationCall): Boolean {
                val origin = call.request.headers[HttpHeaders.Origin]?.lowercase() ?: return true
                if (origin == publicOrigin) return true
                val host = call.request.headers[HttpHeaders.Host]?.lowercase() ?: return false
                return origin == "http://$host" || origin == "https://$host"
            }

            onCall { call ->
                // The segments routing compares: `//api/users` and `/%61pi/users` are `/api/users` here too.
                val path = call.applicationSegments()
                if (path.firstOrNull() != "api") return@onCall
                val method = call.request.httpMethod.value
                // The desktop WebSocket upgrade is a GET; like unsafe methods, it never crosses origins.
                val desktop = RoutePolicy.matches(RoutePolicy.DESKTOP_PATH, path)
                if ((method !in SAFE_METHODS || desktop) && !sameOrigin(call)) {
                    return@onCall reject(call, HttpStatusCode.Forbidden, AccountFailure.FORBIDDEN)
                }
                // An undeclared request never reaches a handler; StatusPages gives the bare status its body.
                val rule =
                    RoutePolicy.rule(method, path) ?: return@onCall call.respond(
                        if (RoutePolicy.methods(path).isEmpty()) HttpStatusCode.NotFound else HttpStatusCode.MethodNotAllowed,
                    )
                val access = rule.access
                if (access == RouteAccess.PUBLIC) return@onCall
                if (call.blocking { components.accounts.setup.required() }) {
                    return@onCall reject(call, HttpStatusCode.Conflict, AccountFailure.SETUP_REQUIRED)
                }
                val role = checkNotNull(access.role)
                if (rule.authentication == RouteAuthentication.OPDS_BASIC) {
                    if (!call.blocking { components.opds.settings.allowed() }) {
                        call.response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_STORE)
                        return@onCall call.respond(HttpStatusCode.NotFound, "")
                    }
                    val secret = opdsPassword(call.request.headers[HttpHeaders.Authorization])
                    val client =
                        secret?.let { call.blocking { components.accounts.readingApiKeys.authenticate(it, ReadingApiKeyScope.OPDS) } }
                    if (client == null) {
                        call.response.headers.append(HttpHeaders.WWWAuthenticate, OPDS_CHALLENGE)
                        return@onCall reject(call, HttpStatusCode.Unauthorized, AccountFailure.UNAUTHENTICATED)
                    }
                    if (!client.user.role.includes(role)) return@onCall reject(call, HttpStatusCode.Forbidden, AccountFailure.FORBIDDEN)
                    call.attributes.put(ReadingClientKey, client)
                    return@onCall
                }
                if (rule.authentication == RouteAuthentication.API_KEY) {
                    val key = call.request.headers[API_KEY_HEADER]
                    val client =
                        call.blocking { components.accounts.readingApiKeys.authenticate(key) }
                            ?: return@onCall reject(call, HttpStatusCode.Unauthorized, AccountFailure.UNAUTHENTICATED)
                    if (!client.user.role.includes(role)) return@onCall reject(call, HttpStatusCode.Forbidden, AccountFailure.FORBIDDEN)
                    call.attributes.put(ReadingClientKey, client)
                    return@onCall
                }
                val token = cookies.token(call)
                val address = call.clientAddress()
                val session = call.blocking { components.accounts.authentication.resolve(token, address) }
                if (session == null) {
                    if (token != null) cookies.clear(call)
                    return@onCall reject(call, HttpStatusCode.Unauthorized, AccountFailure.UNAUTHENTICATED)
                }
                if (!session.user.role.includes(role)) return@onCall reject(call, HttpStatusCode.Forbidden, AccountFailure.FORBIDDEN)
                if (session.renewed) cookies.issue(call, checkNotNull(token), session.expiresAt)
                call.attributes.put(SessionKey, session)
            }
        }

    /** The password of Basic credentials whose user is exactly [OPDS_USER], or null for anything else. */
    internal fun opdsPassword(header: String?): String? {
        val (scheme, encoded) = header?.trim()?.split(' ', limit = 2)?.takeIf { it.size == 2 } ?: return null
        if (!scheme.equals("Basic", ignoreCase = true)) return null
        val decoded = runCatching { String(Base64.getDecoder().decode(encoded.trim()), Charsets.UTF_8) }.getOrNull() ?: return null
        val separator = decoded.indexOf(':')
        if (separator < 0 || decoded.substring(0, separator) != OPDS_USER) return null
        return decoded.substring(separator + 1)
    }

    private suspend fun reject(
        call: ApplicationCall,
        status: HttpStatusCode,
        code: String,
    ) {
        call.response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_STORE)
        call.rawHeader(HttpHeaders.ContentType, REJECTION_TYPE)
        call.respondBytes(ApiJson.encodeToString(ApiError.serializer(), ApiError(code)).encodeToByteArray(), status = status)
    }
}
