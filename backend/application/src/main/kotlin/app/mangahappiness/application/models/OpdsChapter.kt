package app.mangahappiness.application.models

import app.mangahappiness.domain.models.progress.ReadingState

/**
 * A chapter as an OPDS feed lists it. [chapterId] is the reading API's public id when the chapter
 * can be read from verified files, else null (a history or update entry links to its work only).
 * [state] is the key owner's reading state; [lastRead] (from 1) and [lastReadAt] say where a chapter
 * in progress stopped, as the stream numbers its images; [version] and [streamType] build the stream
 * link of a readable chapter; [date] is when the entry happened (downloaded, read or discovered).
 */
class OpdsChapter(
    val libraryId: String,
    val workTitle: String,
    val chapterId: String?,
    val name: String,
    val number: String?,
    val date: Long,
    val pageCount: Int,
    val state: ReadingState,
    val lastRead: Int?,
    val lastReadAt: Long?,
    val version: String?,
    val streamType: String?,
)
