package app.mangahappiness.application.models

import app.mangahappiness.domain.models.download.ChapterGroup
import app.mangahappiness.domain.models.download.DownloadedChapter

/**
 * A chapter of a library work that can be read from local files: its [group] (chapter key, or
 * source identity without a key), the [download] selected for it and the [images] its output lists,
 * in reading order. A listed chapter reads its output only when [images] is first used, and has none
 * when the output no longer matches its manifest's structure.
 */
class ReadableChapter(
    val group: ChapterGroup,
    val download: DownloadedChapter,
    images: () -> List<OutputImage>,
) {
    val images: List<OutputImage> by lazy(images)

    constructor(group: ChapterGroup, download: DownloadedChapter, images: List<OutputImage>) : this(group, download, { images })
}
