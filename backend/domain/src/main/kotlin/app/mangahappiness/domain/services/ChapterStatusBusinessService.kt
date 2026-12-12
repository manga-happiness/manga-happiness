package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.progress.ChapterStatus
import app.mangahappiness.domain.models.progress.ReadingState

object ChapterStatusBusinessService {
    fun statuses(
        state: ReadingState?,
        downloaded: Boolean,
    ): Set<ChapterStatus> =
        buildSet {
            when (state) {
                ReadingState.READ -> {
                    add(ChapterStatus.COMPLETED)
                }

                ReadingState.READING -> {
                    add(ChapterStatus.UNREAD)
                    add(ChapterStatus.STARTED)
                }

                ReadingState.UNREAD, null -> {
                    add(ChapterStatus.UNREAD)
                }
            }
            if (downloaded) add(ChapterStatus.DOWNLOADED)
        }
}
