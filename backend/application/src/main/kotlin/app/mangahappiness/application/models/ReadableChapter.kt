package app.mangahappiness.application.models

import app.mangahappiness.domain.models.download.ChapterGroup
import app.mangahappiness.domain.models.download.DownloadedChapter

/**
 * A chapter of a library work that can be read from local files: its [group] (chapter key, or
 * source identity without a key), the [download] selected for it and the [images] its verified
 * output lists, in reading order.
 */
class ReadableChapter(
    val group: ChapterGroup,
    val download: DownloadedChapter,
    val images: List<OutputImage>,
)
