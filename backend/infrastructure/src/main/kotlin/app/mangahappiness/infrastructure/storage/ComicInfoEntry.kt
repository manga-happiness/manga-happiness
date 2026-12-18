package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile

internal data class ComicInfoEntry(
    val bytes: Long,
    val checksum: String,
) {
    fun manifestField(): JsonArray =
        JsonArray(
            listOf(
                JsonObject(
                    mapOf(
                        "name" to JsonPrimitive(ComicInfoWriter.NAME),
                        "bytes" to JsonPrimitive(bytes),
                        "checksum" to JsonPrimitive(checksum),
                    ),
                ),
            ),
        )

    companion object {
        const val MANIFEST = "manifest.json"
        private val SHA256 = Regex("[0-9a-f]{64}")

        fun of(bytes: ByteArray): ComicInfoEntry = ComicInfoEntry(bytes.size.toLong(), hash(bytes))

        fun declared(manifest: JsonElement): ComicInfoEntry? {
            val field = manifest.field("metadata") ?: return null
            val entries = field as? JsonArray ?: throw FileFailure("INVALID_OUTPUT_MANIFEST")
            if (entries.isEmpty()) return null
            val entry = entries.singleOrNull() ?: throw FileFailure("INVALID_OUTPUT_MANIFEST")
            val bytes = entry.field("bytes")
            val checksum = scalar(entry.field("checksum"))
            if (scalar(entry.field("name")) != ComicInfoWriter.NAME || !bytes.isIntegral() ||
                bytes.longValue() !in 1L..ComicInfoWriter.MAX_BYTES.toLong() || !checksum.matches(SHA256)
            ) {
                throw FileFailure("INVALID_OUTPUT_MANIFEST")
            }
            return ComicInfoEntry(bytes.longValue(), checksum)
        }

        fun expectedNames(
            pages: List<String>,
            metadata: ComicInfoEntry?,
        ): List<String> = pages + listOfNotNull(ComicInfoWriter.NAME.takeIf { metadata != null }, MANIFEST)

        /** Whether [zip] holds the declared `ComicInfo.xml` (or none when [expected] is null), by its size only. */
        fun present(
            zip: ZipFile,
            expected: ComicInfoEntry?,
        ): Boolean {
            val entry = zip.getEntry(ComicInfoWriter.NAME) ?: return expected == null
            return expected != null && !entry.isDirectory && entry.size == expected.bytes
        }

        /** Whether [folder] holds the declared `ComicInfo.xml` (or none when [expected] is null), by its size only. */
        fun present(
            folder: Path,
            expected: ComicInfoEntry?,
        ): Boolean {
            val path = folder.resolve(ComicInfoWriter.NAME)
            if (expected == null) return Files.notExists(path, NOFOLLOW_LINKS)
            return Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) == expected.bytes
        }

        fun verify(
            zip: ZipFile,
            expected: ComicInfoEntry?,
        ): Boolean {
            val entry = zip.getEntry(ComicInfoWriter.NAME) ?: return expected == null
            if (expected == null || entry.isDirectory || entry.size != expected.bytes) return false
            return zip.getInputStream(entry).use { of(it.readNBytes(expected.bytes.toInt() + 1)) == expected }
        }

        fun verify(
            folder: Path,
            expected: ComicInfoEntry?,
        ): Boolean {
            val path = folder.resolve(ComicInfoWriter.NAME)
            if (expected == null) return Files.notExists(path, NOFOLLOW_LINKS)
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) != expected.bytes) return false
            return Files.newInputStream(path, NOFOLLOW_LINKS).use { of(it.readNBytes(expected.bytes.toInt() + 1)) == expected }
        }

        fun verify(
            path: Path,
            cbz: Boolean,
            expected: ComicInfoEntry?,
        ): Boolean =
            if (cbz) {
                ZipFile(path.toFile()).use { zip ->
                    zip.entries().asSequence().count { it.name == ComicInfoWriter.NAME } <= 1 && verify(zip, expected)
                }
            } else {
                verify(path, expected)
            }

        private fun hash(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    }
}
