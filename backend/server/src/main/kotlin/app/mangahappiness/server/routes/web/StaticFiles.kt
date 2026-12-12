package app.mangahappiness.server.routes.web

import io.ktor.http.ContentType
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URL
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** The built Angular application from the configured directory or the bundled `static` resources. */
internal class StaticFiles(
    directory: String,
    private val loader: ClassLoader = StaticFiles::class.java.classLoader,
) {
    private val root = directory.takeIf(String::isNotBlank)?.let { Path.of(it).toAbsolutePath().normalize() }
    private val fingerprints = ConcurrentHashMap<String, Fingerprint>()
    private val bundledVariantLengths = ConcurrentHashMap<String, Long>()

    internal val cachedTagCount: Int get() = fingerprints.size

    fun resolve(
        path: String,
        acceptEncoding: String?,
    ): StaticRepresentation? {
        if (!safeStaticPath(path)) return null
        val relative = path.removePrefix("/")
        val suffix = encodings.values.firstOrNull(relative::endsWith)
        if (suffix != null && locate(relative.removeSuffix(suffix)) != null) return null
        val original = locate(relative) ?: return null
        // A development rebuild can replace hashed filenames while the server is running.
        if (root != null && !fingerprints.containsKey(relative)) {
            fingerprints.keys.removeIf { Files.notExists(root.resolve(it), NOFOLLOW_LINKS) }
        }
        val variants = encodings.mapNotNull { (encoding, extension) -> locate(relative + extension)?.let { encoding to it } }.toMap()
        val encoding = staticEncoding(acceptEncoding, variants.keys)
        val fingerprint =
            fingerprints.compute(relative) { _, cached ->
                cached?.takeIf { it.stamp == original.stamp } ?: fingerprint(original)
            } ?: error("Missing static fingerprint")
        val selected = variants[encoding] ?: original
        val length =
            when {
                encoding == null -> fingerprint.length
                selected.stamp != null -> selected.stamp.length
                else -> bundledVariantLengths.computeIfAbsent(selected.relative) { selected.open().use(::streamLength) }
            }
        val tagSuffix = encodings[encoding]?.replace('.', '-').orEmpty()
        return StaticRepresentation("\"${fingerprint.tag}$tagSuffix\"", length, encoding, variants.isNotEmpty(), selected::open)
    }

    private fun locate(relative: String): File? {
        if (!safeStaticPath(relative)) return null
        if (root != null) {
            val info = diskAttributes(relative) ?: return null
            return File(relative, Stamp(info.size(), info.lastModifiedTime()), null)
        }
        val url = loader.getResource("static/$relative") ?: return null
        if (url.path.endsWith('/')) return null
        if (url.protocol == "file") {
            val path = Path.of(url.toURI())
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || path.toRealPath() != path) return null
        }
        return File(relative, null, url)
    }

    private fun diskAttributes(relative: String): BasicFileAttributes? {
        val base = checkNotNull(root)
        return try {
            val path = base.resolve(relative)
            if (!path.startsWith(base)) return null
            var current = base
            for (segment in relative.split('/').dropLast(1)) {
                if (!Files.isDirectory(current, NOFOLLOW_LINKS)) return null
                current = current.resolve(segment)
            }
            if (!Files.isDirectory(current, NOFOLLOW_LINKS)) return null
            val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            attributes.takeIf { it.isRegularFile && path.toRealPath() == path }
        } catch (_: IOException) {
            null
        } catch (_: InvalidPathException) {
            null
        }
    }

    private fun fingerprint(file: File): Fingerprint {
        val digest = MessageDigest.getInstance("SHA-256")
        val length = DigestInputStream(file.open(), digest).use(::streamLength)
        val tag =
            Base64
                .getUrlEncoder()
                .withoutPadding()
                .encodeToString(digest.digest())
                .take(22)
        return Fingerprint(file.stamp, length, tag)
    }

    private inner class File(
        val relative: String,
        val stamp: Stamp?,
        private val url: URL?,
    ) {
        fun open(): InputStream {
            if (url != null) {
                return if (url.protocol == "file") Files.newInputStream(Path.of(url.toURI()), NOFOLLOW_LINKS) else url.openStream()
            }
            if (diskAttributes(relative) == null) throw NoSuchFileException(relative)
            return Files.newInputStream(checkNotNull(root).resolve(relative), NOFOLLOW_LINKS)
        }
    }

    private data class Stamp(
        val length: Long,
        val modified: FileTime,
    )

    private data class Fingerprint(
        val stamp: Stamp?,
        val length: Long,
        val tag: String,
    )

    private companion object {
        val encodings = mapOf("br" to ".br", "gzip" to ".gz")

        fun streamLength(input: InputStream): Long = input.transferTo(OutputStream.nullOutputStream())
    }
}

internal fun safeStaticPath(path: String): Boolean =
    path.removePrefix("/").split('/').none { it.isEmpty() || it == "." || it == ".." || '\\' in it || ':' in it || '\u0000' in it }

internal fun staticContentType(path: String): ContentType =
    STATIC_TYPES[path.substringAfterLast('/').substringAfterLast('.', "").lowercase()]
        ?.let(ContentType::parse) ?: ContentType.Application.OctetStream

/** Media types of the built frontend files, as they were served before. */
private val STATIC_TYPES =
    mapOf(
        "html" to "text/html",
        "js" to "text/javascript",
        "mjs" to "text/javascript",
        "css" to "text/css",
        "json" to "application/json",
        "map" to "application/json",
        "webmanifest" to "application/manifest+json",
        "svg" to "image/svg+xml",
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "ico" to "image/vnd.microsoft.icon",
        "woff" to "font/woff",
        "woff2" to "font/woff2",
        "ttf" to "font/ttf",
        "txt" to "text/plain",
        "md" to "text/markdown",
        "xml" to "application/xml",
    )
