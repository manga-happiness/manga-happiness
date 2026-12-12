package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.application.DistributionFailure
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException

internal data class PackageFile(
    val path: String,
    val bytes: Long,
    val sha256: String,
)

/** Extracts the published ustar format in a newly created, exclusively owned staging directory. */
internal class PackageArchiveValidator(
    private val maxExpandedBytes: Long = 128L * 1024 * 1024,
    private val maxEntries: Int = 512,
    private val maxFileBytes: Long = 32L * 1024 * 1024,
) {
    fun extract(
        archive: PackageArchiveStaging.Archive,
        destination: Path,
        cancelled: () -> Boolean,
    ): List<PackageFile> {
        if (archive.packageVersion !in RepositoryIndexParser.SUPPORTED_PACKAGE_VERSIONS) unsupported()
        if (archive.bytes !in 1..MAX_ARCHIVE_BYTES || !HASH.matches(archive.sha256) ||
            !Files.isRegularFile(archive.file, NOFOLLOW_LINKS) || Files.size(archive.file) != archive.bytes
        ) {
            invalid("Package length or hash declaration is invalid")
        }
        validateManifest(archive.manifest)
        Files.createDirectory(destination)
        val archiveHash = MessageDigest.getInstance("SHA-256")
        val files =
            try {
                DigestInputStream(Files.newInputStream(archive.file, NOFOLLOW_LINKS), archiveHash).use { compressed ->
                    GZIPInputStream(compressed).use { gzip ->
                        unpack(gzip, destination, cancelled).also {
                            compressed.transferTo(OutputStream.nullOutputStream())
                        }
                    }
                }
            } catch (_: EOFException) {
                invalid("Package archive is truncated")
            } catch (_: ZipException) {
                invalid("Package compression is invalid")
            }
        if (hex.formatHex(archiveHash.digest()) != archive.sha256) invalid("Package integrity differs from offer")
        val byName = files.associateBy(PackageFile::path)
        val declaration = declarationFile(archive.packageVersion)
        if (declaration !in byName) invalid("Package manifest is missing")
        val actual =
            declaredSources(destination, archive.packageVersion).firstOrNull { sameManifest(it, archive.manifest) }
                ?: invalid("Package manifest differs from offer")
        val entrypoint = actual.field("entrypoint").asText()
        if (entrypoint !in byName) invalid("Package entrypoint is missing")
        if ("package.json" in byName) {
            val metadata = readObject(destination.resolve("package.json"))
            if (metadata["type"].asText() != "module" ||
                listOf("scripts", "dependencies").any { it in metadata }
            ) {
                invalid("Package metadata must declare ESM without install scripts or dependencies")
            }
        } else if (entrypoint.endsWith(".js")) {
            invalid("A .js entrypoint requires ESM package metadata")
        }
        checkCancellation(cancelled)
        return files.sortedBy(PackageFile::path)
    }

    /** Every source the extracted package declares in its sources.json list. */
    fun declaredSources(
        files: Path,
        packageVersion: Long,
    ): List<JsonElement> {
        val document = readObject(files.resolve(declarationFile(packageVersion)))
        val sources = document["sources"]
        if (sources !is JsonArray ||
            sources.size !in 1..MAX_DECLARED_SOURCES
        ) {
            invalid("Package declaration must list between 1 and 256 sources")
        }
        val manifests = sources.map { it.also(::validateManifest) }
        if (manifests.map { it.field("id").asText() }.toSet().size != manifests.size) invalid("Package declaration repeats a source ID")
        val first = manifests.first()
        if (manifests.any { it.field("version") != first.field("version") || it.field("entrypoint") != first.field("entrypoint") }) {
            invalid("Sources of one package must share version and entrypoint")
        }
        return manifests
    }

    private fun declarationFile(packageVersion: Long): String =
        when (packageVersion) {
            1L -> "sources.json"
            else -> unsupported()
        }

    fun sameManifest(
        left: JsonElement,
        right: JsonElement,
    ): Boolean {
        validateManifest(left)
        validateManifest(right)
        return sameJson(left, right)
    }

    private fun unpack(
        input: InputStream,
        destination: Path,
        cancelled: () -> Boolean,
    ): List<PackageFile> {
        val source = BoundedArchive(input, maxExpandedBytes, cancelled)
        val paths = mutableMapOf<String, Boolean>()
        val spellings = mutableMapOf<String, String>()
        val files = mutableListOf<PackageFile>()
        val header = ByteArray(BLOCK)
        while (true) {
            source.read(header)
            if (header.all { it == 0.toByte() }) {
                source.end()
                return files
            }
            if (paths.size >= maxEntries) invalid("Package archive has too many entries")
            val checksum = header.indices.sumOf { if (it in 148..155) 32 else header[it].toInt() and 255 }
            if (number(header, 148, 156) != checksum.toLong() || field(header, 257, 262) != "ustar") {
                invalid("Invalid package archive header")
            }
            val directory = header[156] == '5'.code.toByte()
            if (!directory && header[156] != '0'.code.toByte() && header[156] != 0.toByte()) {
                invalid("Package archive contains links or special entries")
            }
            val prefix = field(header, 345, 500)
            val fileName = field(header, 0, 100)
            val fullName = if (prefix.isEmpty()) fileName else "$prefix/$fileName"
            val name = if (directory) fullName.removeSuffix("/") else fullName
            if (!RepositoryIndexParser.isPackagePath(name) || name.equals(".archive.tar.gz", ignoreCase = true) ||
                name.split('/').any { it.equals("node_modules", ignoreCase = true) }
            ) {
                invalid("Unsafe package archive path")
            }
            // Mirrors the SDK's isNativeAddonPath: source packages carry only JavaScript, never Node addons.
            if (!directory && name.substringAfterLast('/').endsWith(".node", ignoreCase = true)) {
                invalid("Package archive contains a native addon")
            }
            registerPath(name, directory, paths, spellings)
            val length = number(header, 124, 136)
            if (length > maxFileBytes || (directory && length != 0L)) invalid("Package archive file exceeds its limit")
            val path = destination.resolve(name)
            if (directory) {
                Files.createDirectories(path)
            } else {
                Files.createDirectories(path.parent)
                val hash = MessageDigest.getInstance("SHA-256")
                Files.newOutputStream(path, CREATE_NEW).use { output ->
                    source.consume(length) { bytes, count ->
                        output.write(bytes, 0, count)
                        hash.update(bytes, 0, count)
                    }
                }
                files += PackageFile(name, length, hex.formatHex(hash.digest()))
                source.consume((BLOCK - length % BLOCK) % BLOCK) { _, _ -> }
            }
        }
    }

    private fun registerPath(
        name: String,
        directory: Boolean,
        paths: MutableMap<String, Boolean>,
        spellings: MutableMap<String, String>,
    ) {
        val key = name.lowercase(Locale.ROOT)
        if (key in paths || (!directory && spellings.containsKey(key))) invalid("Conflicting package paths")
        var current = name
        while (current.isNotEmpty()) {
            val folded = current.lowercase(Locale.ROOT)
            val spelling = spellings.putIfAbsent(folded, current)
            if ((spelling != null && spelling != current) || paths[folded] == false) {
                invalid("Conflicting package paths")
            }
            current = current.substringBeforeLast('/', "")
        }
        paths[key] = directory
    }

    private fun validateManifest(manifest: JsonElement) {
        val version = manifest.field("manifestVersion")
        if (!version.isNumber || version.asDouble() != 1.0) unsupported()
        RepositoryIndexParser().descriptor(manifest)
    }

    private fun readObject(path: Path): JsonObject {
        val document =
            try {
                DistributionJson.parse(decode(Files.readAllBytes(path)))
            } catch (_: SerializationException) {
                invalid("Invalid package metadata JSON")
            }
        return document as? JsonObject ?: invalid("Package metadata must be a JSON object")
    }

    /** Structural equality where numbers compare by value (1 equals 1.0). */
    private fun sameJson(
        left: JsonElement?,
        right: JsonElement?,
    ): Boolean =
        when {
            left.isNumber && right.isNumber -> {
                left.asDouble() == right.asDouble()
            }

            left is JsonObject && right is JsonObject -> {
                left.size == right.size && left.all { (key, value) -> sameJson(value, right[key]) }
            }

            left is JsonArray && right is JsonArray -> {
                left.size == right.size && left.indices.all { sameJson(left[it], right[it]) }
            }

            else -> {
                left != null && left == right
            }
        }

    private class BoundedArchive(
        private val source: InputStream,
        private val limit: Long,
        private val cancelled: () -> Boolean,
    ) {
        private val buffer = ByteArray(64 * 1024)
        private var expanded = 0L

        fun read(bytes: ByteArray) {
            checkCancellation(cancelled)
            if (source.readNBytes(bytes, 0, bytes.size) != bytes.size) throw EOFException()
            account(bytes.size)
        }

        fun consume(
            size: Long,
            copy: (ByteArray, Int) -> Unit,
        ) {
            var remaining = size
            while (remaining > 0) {
                checkCancellation(cancelled)
                val count = source.readNBytes(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                if (count == 0) throw EOFException()
                account(count)
                copy(buffer, count)
                remaining -= count
            }
        }

        fun end() {
            val terminator = ByteArray(BLOCK)
            read(terminator)
            if (terminator.any { it != 0.toByte() }) invalid("Invalid package archive terminator")
            while (true) {
                checkCancellation(cancelled)
                val count = source.readNBytes(buffer, 0, buffer.size)
                if (count == 0) return
                account(count)
                if (count % BLOCK != 0 || (0 until count).any { buffer[it] != 0.toByte() }) {
                    invalid("Invalid package archive padding")
                }
            }
        }

        private fun account(count: Int) {
            expanded += count
            if (expanded > limit) invalid("Expanded package exceeds its limit")
        }
    }

    companion object {
        const val MAX_ARCHIVE_BYTES = 32L * 1024 * 1024
        private const val MAX_DECLARED_SOURCES = 256
        private const val BLOCK = 512
        private val HASH = Regex("[0-9a-f]{64}")
        private val hex = HexFormat.of()

        private fun decode(bytes: ByteArray): String =
            try {
                Charsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            } catch (_: CharacterCodingException) {
                invalid("Package metadata or path is not UTF-8")
            }

        private fun field(
            bytes: ByteArray,
            start: Int,
            end: Int,
        ): String = decode(bytes.copyOfRange(start, (start until end).firstOrNull { bytes[it] == 0.toByte() } ?: end))

        private fun number(
            bytes: ByteArray,
            start: Int,
            end: Int,
        ): Long {
            val value = field(bytes, start, end).trim()
            if (value.isEmpty() || value.any { it !in '0'..'7' }) invalid("Invalid package archive number")
            return value.toLongOrNull(8) ?: invalid("Package archive number exceeds its limit")
        }

        private fun checkCancellation(cancelled: () -> Boolean) {
            if (cancelled()) throw DistributionFailure("CANCELLED", "Package installation cancelled")
        }

        private fun invalid(message: String): Nothing = throw DistributionFailure("INVALID_SOURCE_PACKAGE", message)

        private fun unsupported(): Nothing =
            throw DistributionFailure("INCOMPATIBLE_SOURCE_CONTRACT", "Unsupported source package contract")
    }
}
