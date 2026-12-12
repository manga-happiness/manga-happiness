package app.mangahappiness.domain.models.library

import app.mangahappiness.domain.models.catalog.Chapter

/**
 * The result of comparing a work's durable chapter list with a new list from its source.
 * [chapters] is the whole durable list in source order (newest first), unavailable and
 * superseded chapters kept where they were. [discovered] are new chapters that count as news;
 * [reposts] maps each vanished chapter id to the chapter id that replaced it.
 */
data class ChapterListMerge(
    val chapters: List<LibraryChapter>,
    val discovered: List<Chapter>,
    val reposts: Map<String, String>,
    val vanished: List<String>,
    val reappeared: List<String>,
)
