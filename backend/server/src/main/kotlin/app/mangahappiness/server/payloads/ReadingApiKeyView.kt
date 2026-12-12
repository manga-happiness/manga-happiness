package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.apikey.ReadingApiKey
import kotlinx.serialization.Serializable

/** Metadata of a reading API key; the secret never appears here. */
@Serializable
data class ReadingApiKeyView(
    val id: String,
    val name: String,
    val createdAt: Long,
    val scopes: List<String>,
    val opds: OpdsOptionsView,
) {
    companion object {
        fun of(key: ReadingApiKey) =
            ReadingApiKeyView(key.id, key.name, key.createdAt, key.scopes.map { it.wire }.sorted(), OpdsOptionsView.of(key.opds))
    }
}
