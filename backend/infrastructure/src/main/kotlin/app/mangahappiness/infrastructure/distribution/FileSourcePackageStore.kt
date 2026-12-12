package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.application.DistributionFailure
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.stores.SourcePackageStore
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.ThreadLocalRandom
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** Business-volume store. Durable lifecycle operations and installations retain hashes in SQLite. */
class FileSourcePackageStore(
    private val root: Path,
    private val staging: PackageArchiveStaging,
) : SourcePackageStore {
    private val lock = Any()
    private val pins = mutableMapOf<String, Int>()
    private val validator = PackageArchiveValidator()

    internal data class Content(
        val manifest: JsonElement,
        val archiveBytes: Long,
        val packageVersion: Long,
        val files: List<PackageFile>,
        val directory: Path,
        /** Every source the package declares; a shared package serves several installations. */
        val sources: List<JsonElement>,
    )

    /** Whether the stored package declares exactly this source manifest. */
    internal fun declares(
        content: Content,
        manifest: JsonElement,
    ): Boolean = content.sources.any { validator.sameManifest(it, manifest) }

    override fun publish(
        operationId: String,
        source: AvailableSource,
        cancelled: () -> Boolean,
    ) {
        storage {
            val expected = DistributionJson.parse(source.reference.json).field("manifest") ?: JsonNull
            val exists =
                synchronized(lock) {
                    val entry = path(source.hash)
                    if (!Files.exists(entry, NOFOLLOW_LINKS)) {
                        false
                    } else {
                        val cached = content(entry)
                        if (!declares(cached, expected) || cached.archiveBytes != source.bytes ||
                            cached.packageVersion != source.packageVersion ||
                            expected.field("id").asText() != source.descriptor.id
                        ) {
                            throw SourceFailure("INVALID_SOURCE_PACKAGE")
                        }
                        verify(cached, cancelled)
                        true
                    }
                }
            if (exists) return@storage
            staging.withArchive(operationId, source.reference, cancelled) { archive ->
                if (archive.sha256 != source.hash || archive.manifest.field("id").asText() != source.descriptor.id) {
                    throw SourceFailure("INVALID_SOURCE_PACKAGE")
                }
                publishArchive(archive, cancelled)
            }
        }
    }

    internal fun publishArchive(
        archive: PackageArchiveStaging.Archive,
        cancelled: () -> Boolean = { false },
    ) {
        storage {
            synchronized(lock) {
                if (cancelled()) throw SourceFailure("CANCELLED")
                val target = path(archive.sha256)
                if (Files.exists(target, NOFOLLOW_LINKS)) {
                    val existing = content(target)
                    if (!declares(existing, archive.manifest) ||
                        existing.archiveBytes != archive.bytes || existing.packageVersion != archive.packageVersion
                    ) {
                        throw SourceFailure("INVALID_SOURCE_PACKAGE")
                    }
                    verify(existing, cancelled)
                    return@synchronized
                }
                Files.createDirectories(root)
                check(Files.isDirectory(root, NOFOLLOW_LINKS))
                // The runner user reads revisions through the package-store group (read-only). A
                // plain directory below the setgid store takes the store's group, so everything
                // extracted into it belongs to that group. (A temporary directory would be owner-only.)
                val directory = temporaryDirectory(root)
                try {
                    val files = validator.extract(archive, directory.resolve("files"), cancelled)
                    val inventory =
                        mapOf(
                            "manifest" to archive.manifest,
                            "archiveBytes" to archive.bytes,
                            "packageVersion" to archive.packageVersion,
                            "files" to files.map { mapOf("path" to it.path, "bytes" to it.bytes, "sha256" to it.sha256) },
                        )
                    val manifest =
                        DistributionJson
                            .print(
                                JsonValues.element(
                                    inventory + (
                                        "sources" to
                                            validator.declaredSources(
                                                directory.resolve("files"),
                                                archive.packageVersion,
                                            )
                                    ),
                                ),
                            ).toByteArray(Charsets.UTF_8)
                    Files.write(directory.resolve("inventory.json"), manifest, CREATE_NEW, WRITE)
                    for (file in files) flush(directory.resolve("files").resolve(file.path))
                    flush(directory.resolve("inventory.json"))
                    readOnlyForGroup(directory)
                    if (cancelled()) throw SourceFailure("CANCELLED")
                    Files.move(directory, target, ATOMIC_MOVE)
                } finally {
                    delete(directory)
                }
            }
        }
    }

    internal fun <T> read(
        hash: String,
        action: (Content) -> T,
    ): T =
        storage {
            val entry =
                synchronized(lock) {
                    val path = path(hash)
                    if (!Files.isDirectory(path, NOFOLLOW_LINKS)) throw SourceFailure("PACKAGE_CONTENT_MISSING")
                    content(path).also { pins[hash] = (pins[hash] ?: 0) + 1 }
                }
            try {
                action(entry)
            } finally {
                synchronized(lock) {
                    val count = pins.getValue(hash) - 1
                    if (count == 0) pins.remove(hash) else pins[hash] = count
                }
            }
        }

    override fun releaseStaging(operationId: String) {
        storage { staging.release(operationId) }
    }

    override fun collect(referencedHashes: Set<String>) {
        storage {
            synchronized(lock) {
                if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return@synchronized
                Files.list(root).use { paths ->
                    paths.forEach { entry ->
                        val name = entry.fileName.toString()
                        if (Files.isDirectory(entry, NOFOLLOW_LINKS) &&
                            ((HASH.matches(name) && name !in referencedHashes && name !in pins) || TEMP.matches(name))
                        ) {
                            delete(entry)
                        }
                    }
                }
            }
        }
    }

    private fun content(path: Path): Content {
        val manifestFile = path.resolve("inventory.json")
        val directory = path.resolve("files")
        if (!Files.isDirectory(path, NOFOLLOW_LINKS) || !Files.isDirectory(directory, NOFOLLOW_LINKS) ||
            !Files.isRegularFile(manifestFile, NOFOLLOW_LINKS) || Files.size(manifestFile) > 1024 * 1024
        ) {
            throw SourceFailure("PACKAGE_CONTENT_MISSING")
        }
        val inventory = DistributionJson.parse(Files.readAllBytes(manifestFile).toString(Charsets.UTF_8))
        val files = inventory.field("files")
        if (files !is JsonArray || files.size !in 1..512) throw SourceFailure("PACKAGE_CONTENT_MISSING")
        val declared = inventory.field("sources")
        if (declared !is JsonArray || declared.isEmpty()) throw SourceFailure("PACKAGE_CONTENT_MISSING")
        val manifest = inventory.field("manifest") ?: JsonNull
        return Content(
            manifest,
            inventory.field("archiveBytes").asLong(),
            inventory.field("packageVersion").asLong(),
            files.map { file ->
                val name = file.field("path").asText()
                if (!RepositoryIndexParser.isPackagePath(name)) throw SourceFailure("PACKAGE_CONTENT_MISSING")
                PackageFile(name, file.field("bytes").asLong(), file.field("sha256").asText())
            },
            directory,
            declared.toList(),
        )
    }

    /**
     * Gives a revision fixed modes, whatever the process umask: the group reads and traverses, nobody
     * else does, and nobody but the owner writes, so the runner can never change an installed package.
     * The setgid bit of the folders may drop here; the revision is complete and gets no new entries.
     */
    private fun readOnlyForGroup(directory: Path) {
        if ("posix" !in directory.fileSystem.supportedFileAttributeViews()) return
        Files.walk(directory).use { paths ->
            paths.forEach { path ->
                val permissions = if (Files.isDirectory(path, NOFOLLOW_LINKS)) "rwxr-x---" else "rw-r-----"
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions))
            }
        }
    }

    private fun path(hash: String): Path {
        if (!HASH.matches(hash)) throw SourceFailure("INVALID_SOURCE_PACKAGE")
        if (Files.exists(root, NOFOLLOW_LINKS) && !Files.isDirectory(root, NOFOLLOW_LINKS)) {
            throw SourceFailure("PACKAGE_STORAGE_UNAVAILABLE")
        }
        return root.resolve(hash)
    }

    private fun verify(
        content: Content,
        cancelled: () -> Boolean,
    ) {
        val buffer = ByteArray(64 * 1024)
        for (file in content.files) {
            val path = content.directory.resolve(file.path)
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) != file.bytes) {
                throw SourceFailure("PACKAGE_CONTENT_MISSING")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(Files.newInputStream(path, NOFOLLOW_LINKS), digest).use { input ->
                while (true) {
                    if (cancelled()) throw SourceFailure("CANCELLED")
                    if (input.read(buffer) < 0) break
                }
            }
            if (HexFormat.of().formatHex(digest.digest()) != file.sha256) throw SourceFailure("PACKAGE_CONTENT_MISSING")
        }
    }

    private fun flush(path: Path) {
        FileChannel.open(path, WRITE).use { it.force(true) }
    }

    @OptIn(ExperimentalPathApi::class)
    private fun delete(path: Path) {
        if (Files.isDirectory(path, NOFOLLOW_LINKS)) path.deleteRecursively()
    }

    private fun <T> storage(action: () -> T): T =
        try {
            action()
        } catch (failure: DistributionFailure) {
            throw SourceFailure(
                failure.code,
                failure.code in setOf("TRANSFER_IN_USE", "TRANSFER_CAPACITY", "PACKAGE_STAGING_UNAVAILABLE"),
                httpStatus = failure.httpStatus,
            )
        } catch (_: SerializationException) {
            throw SourceFailure("INVALID_SOURCE_PACKAGE")
        } catch (_: IOException) {
            throw SourceFailure("PACKAGE_STORAGE_UNAVAILABLE", true)
        }

    private companion object {
        val HASH = Regex("[a-f0-9]{64}")
        val TEMP = Regex("\\.package-[0-9]+")

        /** A new `.package-<digits>` directory under [root], named like the temporary ones cleanup recognizes. */
        fun temporaryDirectory(root: Path): Path {
            repeat(16) {
                try {
                    return Files.createDirectory(root.resolve(".package-${ThreadLocalRandom.current().nextLong(Long.MAX_VALUE)}"))
                } catch (_: FileAlreadyExistsException) {
                    // Try another name.
                }
            }
            throw IOException("No free temporary package directory")
        }
    }
}
