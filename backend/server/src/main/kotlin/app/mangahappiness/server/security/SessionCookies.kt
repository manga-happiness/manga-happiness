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
 * The session cookie, and with the same attributes the known-device and pending code-step cookies:
 * `HttpOnly`, `SameSite=Strict`, `Path` of the deployment prefix ([path], `/`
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
    fun token(call: ApplicationCall): String? = value(call, NAME)

    fun token(cookieHeaders: List<String>): String? = value(cookieHeaders, NAME)

    /** The known-device token of the request, without decoding it. */
    fun deviceToken(call: ApplicationCall): String? = value(call, DEVICE)

    /** The token of the pending code step of the request, without decoding it. */
    fun challengeToken(call: ApplicationCall): String? = value(call, CHALLENGE)

    fun issue(
        call: ApplicationCall,
        token: String,
        expiresAt: Long,
    ) = write(call, NAME, token, maxOf(0, expiresAt - clock()) / 1000)

    fun clear(call: ApplicationCall) = write(call, NAME, "", 0)

    /** Marks the browser as a known device for [DEVICE_MAX_AGE_SECONDS] after this sign-in. */
    fun issueDevice(
        call: ApplicationCall,
        token: String,
    ) = write(call, DEVICE, token, DEVICE_MAX_AGE_SECONDS)

    fun issueChallenge(
        call: ApplicationCall,
        token: String,
        expiresAt: Long,
    ) = write(call, CHALLENGE, token, maxOf(0, expiresAt - clock()) / 1000)

    fun clearChallenge(call: ApplicationCall) = write(call, CHALLENGE, "", 0)

    private fun value(
        call: ApplicationCall,
        name: String,
    ): String? =
        value(
            call.request.headers
                .getAll(HttpHeaders.Cookie)
                .orEmpty(),
            name,
        )

    private fun value(
        cookieHeaders: List<String>,
        name: String,
    ): String? =
        cookieHeaders
            .asSequence()
            .flatMap { it.split(';') }
            .map(String::trim)
            .firstOrNull { it.startsWith("$name=") }
            ?.substringAfter('=')

    private fun write(
        call: ApplicationCall,
        name: String,
        value: String,
        maxAgeSeconds: Long,
    ) {
        val expires = if (maxAgeSeconds > 0) clock() + maxAgeSeconds * 1000 else 0
        val secure = secureByConfiguration || call.isHttps()
        val cookie =
            buildString {
                append(name).append('=').append(value)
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

        /** The known-device cookie; it spares the browser the lockout others cause to its accounts. */
        const val DEVICE = "manga_device"

        /** The cookie of a pending code step, between a correct password and its code. */
        const val CHALLENGE = "manga_login"
        const val DEVICE_MAX_AGE_SECONDS = 400L * 24 * 60 * 60
        private val DATE = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).withZone(ZoneOffset.UTC)
    }
}
