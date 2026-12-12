package app.mangahappiness.application.models

import app.mangahappiness.domain.models.imports.ChapterImportItem
import app.mangahappiness.domain.models.imports.ChapterImportSession
import app.mangahappiness.domain.services.ChapterImportBusinessService

/**
 * A session with its items, the conflicts and blockers computed by the server, the published
 * limits, the titles of the library works its items point at or suggest ([works], by library ID),
 * the chapter each assigned item points at ([chapters], by item ID) and the canonical number
 * recognized for each item with the title of its assigned or suggested work ([numbers], by item ID).
 */
data class ImportSessionView(
    val session: ChapterImportSession,
    val items: List<ChapterImportItem>,
    val conflicts: Set<String>,
    val blockers: Set<ChapterImportBusinessService.Blocker>,
    val works: Map<String, String>,
    val chapters: Map<String, ImportWorkChapter>,
    val numbers: Map<String, String?>,
    val limits: ImportLimits,
)
