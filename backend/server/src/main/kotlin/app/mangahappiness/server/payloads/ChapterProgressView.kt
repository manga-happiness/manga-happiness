package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.library.CategoryRule
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.progress.ReadingPosition
import kotlinx.serialization.Serializable

@Serializable
data class ChapterProgressView(
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val state: String,
    val position: ReadingPositionView?,
    val revision: Long,
    val updatedAt: Long,
) {
    companion object {
        fun of(value: ChapterProgress) =
            ChapterProgressView(
                value.chapter.sourceId,
                value.chapter.mangaId,
                value.chapter.chapterId,
                value.state.wire,
                value.position?.let(ReadingPositionView::of),
                value.revision,
                value.updatedAt,
            )
    }
}
