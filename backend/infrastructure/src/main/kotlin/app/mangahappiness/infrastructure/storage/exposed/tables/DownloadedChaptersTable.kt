package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull

/** The `downloaded_chapters` table of the business schema. */
internal object DownloadedChaptersTable : Table("downloaded_chapters") {
    val id = integer("id").autoIncrement()
    val downloadId = text("download_id")
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.RESTRICT).nullable()
    val chapterKey = text("chapter_key").nullable()
    val sourceId = text("source_id")
    val mangaId = text("manga_id")
    val chapterId = text("chapter_id")
    val chapterNumber = text("chapter_number").nullable()
    val mangaTitle = text("manga_title")
    val chapterName = text("chapter_name")
    val relativePath = text("relative_path")
    val format = text("format")
    val fileCount = integer("file_count")
    val bytes = long("bytes")
    val origin = text("origin")
    val createdAt = long("created_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(downloadId)
        uniqueIndex(relativePath)
        index("downloaded_chapters_key", true, libraryId, chapterKey, filterCondition = { chapterKey.isNotNull() })
        index("downloaded_chapters_identity", true, sourceId, mangaId, chapterId, filterCondition = { chapterKey.isNull() })
        index("downloaded_chapters_number", true, libraryId, chapterNumber, filterCondition = {
            libraryId.isNotNull() and chapterNumber.isNotNull()
        })
        index("downloaded_chapters_source_number", true, sourceId, mangaId, chapterNumber, filterCondition = {
            libraryId.isNull() and chapterNumber.isNotNull()
        })
        index("downloaded_chapters_work", false, sourceId, mangaId)
        index("downloaded_chapters_library", false, libraryId)
    }
}
