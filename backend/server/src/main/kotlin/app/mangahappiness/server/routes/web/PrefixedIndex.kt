package app.mangahappiness.server.routes.web

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference

/**
 * The `index.html` of [files] with its `<base href="/"` rewritten to the deployment [prefix], for a
 * server mounted under one. One rewritten copy is kept and derived again when the original's ETag
 * changes (a new build in the frontend directory). It is served without `Content-Encoding` or
 * `Vary`: the build variants do not carry the prefix. An index without exactly one
 * `<base href="/"` fails, answering 500.
 */
internal class PrefixedIndex(
    private val files: StaticFiles,
    private val prefix: String,
) {
    private val cached = AtomicReference<Entry?>()

    fun resolve(): StaticRepresentation? {
        val original = files.resolve(INDEX, null) ?: return null
        val entry = cached.get()?.takeIf { it.source == original.etag } ?: rewrite(original).also(cached::set)
        val bytes = entry.bytes
        return StaticRepresentation(entry.etag, bytes.size.toLong(), null, false) { ByteArrayInputStream(bytes) }
    }

    private fun rewrite(original: StaticRepresentation): Entry {
        val html = original.open().use { it.readAllBytes() }.decodeToString()
        val count = Regex(Regex.escape(BASE)).findAll(html).count()
        check(count == 1) { "The frontend index.html must contain exactly one $BASE" }
        val bytes = html.replace(BASE, "<base href=\"$prefix/\"").encodeToByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val tag =
            Base64
                .getUrlEncoder()
                .withoutPadding()
                .encodeToString(digest)
                .take(22)
        return Entry(original.etag, bytes, "\"$tag\"")
    }

    private class Entry(
        val source: String,
        val bytes: ByteArray,
        val etag: String,
    )

    companion object {
        const val INDEX = "/index.html"
        private const val BASE = "<base href=\"/\""
    }
}
