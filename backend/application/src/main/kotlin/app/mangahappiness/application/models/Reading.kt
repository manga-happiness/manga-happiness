package app.mangahappiness.application.models

import app.mangahappiness.domain.models.source.SourcePage

/**
 * A chapter opened by one user, kept in memory only. Downloaded readings name the downloaded chapter
 * server-side;
 * online readings keep the page references, which never leave the server.
 */
data class Reading(
    val id: String,
    val userId: String,
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val origin: ReaderOrigin,
    val imageCount: Int,
    val downloadId: String? = null,
    val pages: List<SourcePage> = emptyList(),
    val sourceRevision: String? = null,
    val visit: ReaderVisit? = null,
)
