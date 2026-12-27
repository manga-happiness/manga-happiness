package app.mangahappiness.server.http

import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import java.security.MessageDigest
import java.util.Base64

/**
 * The security headers of every response, errors, the deployment prefix gate's answers, static
 * files, images and event streams included: no MIME sniffing, the referrer only within this
 * origin, no framing, no camera, microphone, location, payment or USB, and a content security
 * policy by kind of answer: [APPLICATION_POLICY] outside `/api` (the Angular application and its
 * files) and [API_POLICY] under it, so an image or document the API serves runs nothing when opened
 * directly. A page under `/api` sets its own policy before answering (the Swagger page authorizes
 * its inline script by hash, see [pagePolicy]). A header the route already set is kept and never
 * sent twice. `Strict-Transport-Security` is sent only when the request is HTTPS ([isHttps]).
 *
 * Installed before every other plugin; the headers are written when the call answers, so every
 * answer of any plugin or route carries them.
 */
val SecurityHeaders =
    createApplicationPlugin("SecurityHeaders") {
        onCallRespond { call ->
            if (call.response.isCommitted) return@onCallRespond
            COMMON.forEach { (name, value) -> call.headerUnlessSet(name, value) }
            val path = call.applicationPath()
            val api = path == "/api" || path.startsWith("/api/")
            call.headerUnlessSet(CONTENT_SECURITY_POLICY, if (api) API_POLICY else APPLICATION_POLICY)
            if (call.isHttps()) call.headerUnlessSet(HttpHeaders.StrictTransportSecurity, HSTS)
        }
    }

/** The `Content-Security-Policy` response header. */
const val CONTENT_SECURITY_POLICY = "Content-Security-Policy"

/**
 * The policy of an application page: its own scripts, styles (inline ones included, which the
 * component library applies at run time), images (`data:` and `blob:` included), connections and
 * workers, and nothing framed, embedded or posted elsewhere. Inline scripts run only when their
 * SHA-256 is one of [scriptHashes] (`'sha256-…'` sources, see [inlineScriptHashes]).
 */
fun pagePolicy(scriptHashes: List<String> = emptyList()): String =
    listOf(
        "default-src 'self'",
        (listOf("script-src 'self'") + scriptHashes).joinToString(" "),
        "style-src 'self' 'unsafe-inline'",
        "img-src 'self' data: blob:",
        "connect-src 'self'",
        "worker-src 'self' blob:",
        "font-src 'self'",
        "object-src 'none'",
        "base-uri 'self'",
        "form-action 'self'",
        "frame-ancestors 'none'",
    ).joinToString("; ")

/** The `'sha256-…'` sources of every inline `<script>` of [html], for [pagePolicy]. */
fun inlineScriptHashes(html: String): List<String> =
    INLINE_SCRIPT
        .findAll(html)
        .map { match ->
            val digest = MessageDigest.getInstance("SHA-256").digest(match.groupValues[1].encodeToByteArray())
            "'sha256-${Base64.getEncoder().encodeToString(digest)}'"
        }.toList()

/** The policy of the Angular application and its files. */
val APPLICATION_POLICY: String = pagePolicy()

/** The policy of every other answer under `/api`: nothing loads or runs, not even inside a frame. */
const val API_POLICY = "default-src 'none'; frame-ancestors 'none'; sandbox"

private fun ApplicationCall.headerUnlessSet(
    name: String,
    value: String,
) {
    if (!response.headers.contains(name)) response.headers.append(name, value)
}

private val COMMON =
    listOf(
        "X-Content-Type-Options" to "nosniff",
        "Referrer-Policy" to "same-origin",
        "X-Frame-Options" to "DENY",
        "Permissions-Policy" to "camera=(), microphone=(), geolocation=(), payment=(), usb=()",
    )

private const val HSTS = "max-age=31536000"

/** An inline script: a `<script>` element without attributes, so without `src`. */
private val INLINE_SCRIPT = Regex("<script>([\\s\\S]*?)</script>")
