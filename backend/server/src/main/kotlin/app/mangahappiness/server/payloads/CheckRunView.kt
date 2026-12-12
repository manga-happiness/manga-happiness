package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.library.ChapterCheckRun
import kotlinx.serialization.Serializable

@Serializable
data class CheckRunView(
    val id: String,
    val origin: String,
    val libraryId: String?,
    val state: String,
    val startedAt: Long,
    val finishedAt: Long?,
    val items: List<CheckItemView>,
) {
    companion object {
        fun of(value: ChapterCheckRun) =
            CheckRunView(
                value.id,
                value.origin.name,
                value.libraryId,
                value.state.name,
                value.startedAt,
                value.finishedAt,
                value.items.map { CheckItemView(it.libraryId, it.title, it.sourceId, it.outcome.name, it.reason, it.discovered, it.at) },
            )
    }
}
