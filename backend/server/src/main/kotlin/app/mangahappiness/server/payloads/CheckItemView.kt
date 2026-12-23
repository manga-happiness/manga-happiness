package app.mangahappiness.server.payloads

import app.mangahappiness.application.models.ChapterCheckWork
import kotlinx.serialization.Serializable

/**
 * One work of a chapter check report. While the work is still in the library ([inLibrary]) it
 * carries its stored cover, its public address at the source and the source segment of its page.
 */
@Serializable
data class CheckItemView(
    val libraryId: String,
    val title: String,
    val sourceId: String,
    val outcome: String,
    val reason: String?,
    val discovered: Int,
    val at: Long,
    val inLibrary: Boolean,
    val coverUrl: String?,
    val url: String?,
    val librarySourceId: String?,
    /** The status of an HTTP failure, when the source reported one. */
    val httpStatus: Int?,
) {
    companion object {
        fun of(value: ChapterCheckWork) =
            CheckItemView(
                value.item.libraryId,
                value.item.title,
                value.item.sourceId,
                value.item.outcome.name,
                value.item.reason,
                value.item.discovered,
                value.item.at,
                value.inLibrary,
                value.coverUrl,
                value.url,
                value.librarySourceId,
                value.item.httpStatus,
            )
    }
}
