package app.mangahappiness.server.payloads

import app.mangahappiness.application.models.ReadingHistoryEntry
import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.Serializable

@Serializable
data class ReadingHistoryEntryView(
    val libraryId: String,
    val title: String,
    val coverUrl: String?,
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val chapterName: String?,
    val chapterNumber: String?,
    val readAt: Long,
    val state: String,
    val position: ReadingPositionView?,
    val readable: Boolean,
) {
    companion object {
        fun of(entry: ReadingHistoryEntry) =
            ReadingHistoryEntryView(
                entry.libraryId,
                entry.title,
                entry.coverVersion?.let { "api/library/entries/${entry.libraryId.encodeURLPathPart()}/cover?v=$it" },
                entry.chapter.sourceId,
                entry.chapter.mangaId,
                entry.chapter.chapterId,
                entry.chapterName,
                entry.chapterNumber,
                entry.readAt,
                entry.state.wire,
                entry.position?.let(ReadingPositionView::of),
                entry.readable,
            )
    }
}
