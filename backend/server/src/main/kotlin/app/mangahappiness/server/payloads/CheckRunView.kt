package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.library.ChapterCheckRun
import kotlinx.serialization.Serializable

/** The summary of one chapter check; its works are listed page by page by their own route. */
@Serializable
data class CheckRunView(
    val id: String,
    val origin: String,
    val libraryId: String?,
    val state: String,
    val startedAt: Long,
    val finishedAt: Long?,
    val counts: CheckCountsView,
    val scope: String,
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
                CheckCountsView(
                    value.counts.total,
                    value.counts.checked,
                    value.counts.withNews,
                    value.counts.failed,
                    value.counts.skipped,
                    value.counts.pending,
                ),
                value.scope.name,
            )
    }
}
