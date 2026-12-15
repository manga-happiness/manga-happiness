package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.LibraryFilters
import app.mangahappiness.application.models.PersonalLibrarySort
import app.mangahappiness.domain.models.progress.ChapterStatus
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.Serializable

@Serializable
internal data class StoredLibraryFilters(
    val statuses: Set<String>? = null,
    val sort: String? = null,
    val hideNsfw: Boolean? = null,
    val serverCategoryIds: Set<String>? = null,
    val personalCategoryIds: Set<String>? = null,
) {
    companion object {
        fun decode(value: String?): LibraryFilters {
            val stored = value?.let { JsonValues.json.decodeFromString<StoredLibraryFilters>(it) } ?: return LibraryFilters()
            return LibraryFilters(
                stored.statuses?.mapNotNull { name -> ChapterStatus.entries.find { it.name == name } }?.toSet(),
                stored.sort?.let { key -> PersonalLibrarySort.entries.find { it.parameter == key } },
                stored.hideNsfw,
                stored.serverCategoryIds,
                stored.personalCategoryIds,
            )
        }

        fun encode(value: LibraryFilters): String =
            JsonValues.json.encodeToString(
                StoredLibraryFilters(
                    value.statuses?.map { it.name }?.toSet(),
                    value.sort?.parameter,
                    value.hideNsfw,
                    value.serverCategoryIds,
                    value.personalCategoryIds,
                ),
            )
    }
}
