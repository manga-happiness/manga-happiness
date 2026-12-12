package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.models.BrowserUserAgent
import app.mangahappiness.application.models.BrowserUserAgentOrigin
import app.mangahappiness.application.stores.BrowserUserAgentStore
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * The shared User-Agent as last observed, in [file] of the runtime volume: next to the source sessions whose
 * identity (and challenge cookies) depend on it, so both go together, and never in business SQLite or backups. A
 * link, an unreadable file or an unknown shape reads as absent.
 */
class FileBrowserUserAgentStore(
    private val file: Path,
) : BrowserUserAgentStore {
    @Synchronized
    override fun browserUserAgent(): BrowserUserAgent? {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null
        return try {
            val document = Json.parseToJsonElement(Files.readString(file)) as? JsonObject ?: return null
            val userAgent = (document["userAgent"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() && it.length <= MAX_LENGTH }
            val origin = (document["origin"] as? JsonPrimitive)?.content?.let { name -> STORED.firstOrNull { it.name == name } }
            val observedAt = (document["observedAt"] as? JsonPrimitive)?.longOrNull
            if (userAgent == null || origin == null || observedAt == null) null else BrowserUserAgent(userAgent, origin, observedAt)
        } catch (_: IOException) {
            null
        } catch (_: SerializationException) {
            null
        }
    }

    @Synchronized
    override fun saveBrowserUserAgent(value: BrowserUserAgent) {
        require(value.origin in STORED) { "Only a User-Agent a solver reported is stored" }
        require(value.userAgent.isNotBlank() && value.userAgent.length <= MAX_LENGTH) { "Invalid User-Agent" }
        val document =
            buildJsonObject {
                put("userAgent", value.userAgent)
                put("origin", value.origin.name)
                put("observedAt", value.observedAt)
            }
        try {
            val directory = file.toAbsolutePath().parent
            Files.createDirectories(directory)
            val temporary = Files.createTempFile(directory, ".browser-user-agent-", ".tmp")
            try {
                Files.writeString(temporary, document.toString())
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temporary)
            }
        } catch (failure: IOException) {
            throw UncheckedIOException("The shared User-Agent could not be saved", failure)
        }
    }

    private companion object {
        const val MAX_LENGTH = 1024
        val STORED = listOf(BrowserUserAgentOrigin.FLARESOLVERR, BrowserUserAgentOrigin.BROWSER)
    }
}
