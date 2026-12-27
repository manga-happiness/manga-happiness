package app.mangahappiness.server.security

import app.mangahappiness.server.http.isHttps
import app.mangahappiness.server.http.session
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The session cookie: `HttpOnly`, `SameSite=Strict`, `Path` of the deployment prefix ([path], `/`
 * at the root), and `Secure` when the configured public URL uses HTTPS or the request arrived over
 * HTTPS, directly or through a local reverse proxy ([isHttps]). These cookies authenticate application users and are
 * unrelated to source CookieJars, which stay in the runtime volume.
 */
class SessionCookies(
    publicUrl: String,
    private val path: String = "/",
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val secureByConfiguration = publicUrl.startsWith("https://", ignoreCase = true)

    /** The session token of the request's `Cookie` headers, without decoding it. */
    fun token(call: ApplicationCall): String? =
        token(
            call.request.headers
                .getAll(HttpHeaders.Cookie)
                .orEmpty(),
        )

    fun token(cookieHeaders: List<String>): String? =
        cookieHeaders
            .asSequence()
            .flatMap { it.split(';') }
            .map(String::trim)
            .firstOrNull { it.startsWith("$NAME=") }
            ?.substringAfter('=')

    fun issue(
        call: ApplicationCall,
        token: String,
        expiresAt: Long,
    ) = write(call, token, maxOf(0, expiresAt - clock()) / 1000)

    fun clear(call: ApplicationCall) = write(call, "", 0)

    private fun write(
        call: ApplicationCall,
        value: String,
        maxAgeSeconds: Long,
    ) {
        val expires = if (maxAgeSeconds > 0) clock() + maxAgeSeconds * 1000 else 0
        val secure = secureByConfiguration || call.isHttps()
        val cookie =
            buildString {
                append(NAME).append('=').append(value)
                append("; Path=").append(path)
                append("; Max-Age=").append(maxAgeSeconds)
                append("; Expires=").append(DATE.format(Instant.ofEpochMilli(expires)))
                if (secure) append("; Secure")
                append("; HttpOnly")
                append("; SameSite=Strict")
            }
        call.response.headers.append(HttpHeaders.SetCookie, cookie, safeOnly = false)
    }

    companion object {
        const val NAME = "manga_session"
        private val DATE = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).withZone(ZoneOffset.UTC)
    }
}
