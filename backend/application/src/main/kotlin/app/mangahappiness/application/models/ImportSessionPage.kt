package app.mangahappiness.application.models

import app.mangahappiness.domain.models.imports.ChapterImportSession

/** One page of finished import sessions, newest finished first, with how many the history holds. */
data class ImportSessionPage(
    val sessions: List<ChapterImportSession>,
    val total: Int,
)
