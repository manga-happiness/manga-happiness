package app.mangahappiness.application.models

import app.mangahappiness.domain.models.imports.ChapterImportItem
import app.mangahappiness.domain.models.imports.ChapterImportSession
import app.mangahappiness.domain.services.ChapterImportBusinessService

/**
 * A session with its items, the conflicts and blockers computed by the server, the published
 * limits, the titles of the library works its items point at or suggest ([works], by library ID),
 * the chapter each assigned item points at ([chapters], by item ID) and the canonical number
 * recognized for each item with the title of its assigned or suggested work ([numbers], by item ID).
 * It also names the owner ([ownerName]), says whether the queue is applying the session now
 * ([running]) and its place in the queue counted from 1 ([queuePlace]), and, in the review, the other
 * imports of the queue that import the chapter of an item ([elsewhere], by item ID), and whether its
 * failed chapters can be imported again ([retryable]).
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
    val ownerName: String? = null,
    val running: Boolean = false,
    val queuePlace: Int? = null,
    val elsewhere: Map<String, List<ImportElsewhere>> = emptyMap(),
    val retryable: Boolean = false,
)
