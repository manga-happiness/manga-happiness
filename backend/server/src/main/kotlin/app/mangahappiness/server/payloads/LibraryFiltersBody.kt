package app.mangahappiness.server.payloads

import app.mangahappiness.application.models.LibraryFilterScope
import app.mangahappiness.application.models.LibraryFilters
import app.mangahappiness.application.models.PersonalLibrarySort
import app.mangahappiness.domain.models.progress.ChapterStatus
import app.mangahappiness.server.http.InvalidRequest
import kotlinx.serialization.Serializable

@Serializable
internal data class LibraryFiltersBody(
    val statuses: Set<String>? = null,
    val sort: String? = null,
    val hideNsfw: Boolean? = null,
    val serverCategoryIds: Set<String>? = null,
    val personalCategoryIds: Set<String>? = null,
) {
    fun changes(scope: LibraryFilterScope): LibraryFilters {
        if (scope == LibraryFilterScope.SERVER && (sort != null || personalCategoryIds != null)) throw InvalidRequest()
        val filters =
            LibraryFilters(
                statuses?.map { value -> ChapterStatus.entries.find { it.name.lowercase() == value } ?: throw InvalidRequest() }?.toSet(),
                sort?.let { value -> PersonalLibrarySort.entries.find { it.parameter == value } ?: throw InvalidRequest() },
                hideNsfw,
                serverCategoryIds,
                personalCategoryIds,
            )
        if (filters == LibraryFilters()) throw InvalidRequest()
        return filters
    }

    companion object {
        fun of(value: LibraryFilters): LibraryFiltersBody =
            LibraryFiltersBody(
                value.statuses?.map { it.name.lowercase() }?.toSet(),
                value.sort?.parameter,
                value.hideNsfw,
                value.serverCategoryIds,
                value.personalCategoryIds,
            )
    }
}
