package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.library.CategoryRule
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.progress.ReadingPosition
import kotlinx.serialization.Serializable

@Serializable
data class ReadingPositionView(
    val sourcePage: Int,
    val part: Int,
    val imageIndex: Int,
) {
    companion object {
        fun of(value: ReadingPosition) = ReadingPositionView(value.sourcePage, value.part, value.imageIndex)
    }
}
