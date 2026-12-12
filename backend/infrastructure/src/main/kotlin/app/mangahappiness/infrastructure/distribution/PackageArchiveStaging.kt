package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.application.DistributionFailure
import app.mangahappiness.application.stores.RepositoryHeaderStore
import app.mangahappiness.domain.models.source.SourcePackageReference
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.HexFormat

/** Stores one bounded archive per durable operation. The caller owns its lifecycle. */
class PackageArchiveStaging(
    private val root: Path,
    private val distribution: HttpSourceRepositoryDistribution,
    private val credentials: RepositoryHeaderStore,
) {
    private val lock = Any()
    private val active = mutableMapOf<String, Long>()

    data class Archive(
        val file: Path,
        val bytes: Long,
        val sha256: String,
        val packageVersion: Long,
        val manifest: JsonElement,
    )

    fun <T> withArchive(
        operationId: String,
        reference: SourcePackageReference,
        cancelled: () -> Boolean = { false },
        transfer: (Archive) -> T,
    ): T {
        val offer =
            try {
                DistributionJson.parse(reference.json)
            } catch (_: SerializationException) {
                throw DistributionFailure("INVALID_SOURCE_PACKAGE", "The selected offer has invalid archive metadata")
            }
        val descriptor = offer.field("package")
        val origin = offer.field("repositoryUrl").asText()
        val hash = descriptor.field("sha256").asText()
        val bytes = descriptor.field("bytes").asLong()
        if (!HASH.matches(hash) || bytes !in 1..MAX_ARCHIVE || origin.isBlank()) {
            throw DistributionFailure("INVALID_SOURCE_PACKAGE", "The selected offer has invalid archive metadata")
        }
        val name = key(operationId)
        val file = root.resolve("$name.archive")
        val partial = root.resolve("$name.partial")
        reserve(name, file, bytes)
        try {
            if (!matches(file, bytes, hash)) {
                Files.deleteIfExists(file)
                Files.deleteIfExists(partial)
                Files.newOutputStream(partial, java.nio.file.StandardOpenOption.CREATE_NEW, WRITE).use { output ->
                    distribution.downloadPackage(
                        descriptor.field("url").asText(),
                        origin,
                        credentials.headers(origin),
                        bytes,
                        hash,
                        output,
                        offer.field("localIndexGitHubScope").takeIf { it.isText }?.asText(),
                        cancelled,
                    )
                }
                FileChannel.open(partial, WRITE).use { it.force(true) }
                Files.move(partial, file, ATOMIC_MOVE)
            }
            if (cancelled()) throw DistributionFailure("CANCELLED", "Package acquisition was cancelled")
            return transfer(Archive(file, bytes, hash, descriptor.field("packageVersion").asLong(), offer.field("manifest") ?: JsonNull))
        } catch (_: IOException) {
            throw DistributionFailure("PACKAGE_STAGING_UNAVAILABLE", "Package staging is unavailable")
        } finally {
            synchronized(lock) {
                try {
                    Files.deleteIfExists(partial)
                } finally {
                    active.remove(name)
                }
            }
        }
    }

    fun release(operationId: String) {
        val name = key(operationId)
        synchronized(lock) {
            if (name in active) return
            Files.deleteIfExists(root.resolve("$name.archive"))
            Files.deleteIfExists(root.resolve("$name.partial"))
        }
    }

    fun recover(activeOperations: Collection<String>) {
        synchronized(lock) {
            if (Files.notExists(root, NOFOLLOW_LINKS)) return
            check(Files.isDirectory(root, NOFOLLOW_LINKS))
            val retained = activeOperations.mapTo(mutableSetOf(), ::key)
            Files.list(root).use { files ->
                files.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.forEach { path ->
                    val name = path.fileName.toString()
                    if (STAGED_FILE.matches(name)) {
                        val owner = name.substringBefore('.')
                        if (owner !in active && (name.endsWith(".partial") || owner !in retained)) Files.deleteIfExists(path)
                    }
                }
            }
        }
    }

    private fun reserve(
        name: String,
        file: Path,
        bytes: Long,
    ) {
        synchronized(lock) {
            Files.createDirectories(root)
            check(Files.isDirectory(root, NOFOLLOW_LINKS))
            if (name in active) throw DistributionFailure("TRANSFER_IN_USE", "Package archive is already in use")
            val stored =
                Files.list(root).use { files ->
                    files
                        .filter { it != file && it.fileName.toString().endsWith(".archive") && Files.isRegularFile(it, NOFOLLOW_LINKS) }
                        .filter { it.fileName.toString().removeSuffix(".archive") !in active }
                        .mapToLong(Files::size)
                        .sum()
                }
            if (stored + active.values.sum() + bytes > MAX_STAGING) {
                throw DistributionFailure("TRANSFER_CAPACITY", "Package staging storage is full")
            }
            active[name] = bytes
        }
    }

    private fun matches(
        file: Path,
        bytes: Long,
        hash: String,
    ): Boolean {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) != bytes) return false
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file).use { source ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = source.read(buffer)
                if (count == -1) break
                digest.update(buffer, 0, count)
            }
        }
        return HexFormat.of().formatHex(digest.digest()) == hash
    }

    private fun key(id: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8)))

    private companion object {
        const val MAX_ARCHIVE = 32L * 1024 * 1024
        const val MAX_STAGING = 256L * 1024 * 1024
        val HASH = Regex("[0-9a-f]{64}")
        val STAGED_FILE = Regex("[0-9a-f]{64}\\.(?:archive|partial)")
    }
}
