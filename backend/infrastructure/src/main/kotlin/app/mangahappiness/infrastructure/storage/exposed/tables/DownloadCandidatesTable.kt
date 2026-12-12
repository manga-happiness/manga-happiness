package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `download_candidates` table of the business schema. */
internal object DownloadCandidatesTable : Table("download_candidates") {
    val id = integer("id").autoIncrement()
    val downloadId = text("download_id")
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE).nullable()
    val chapterKey = text("chapter_key").nullable()
    val sourceId = text("source_id")
    val mangaId = text("manga_id")
    val chapterId = text("chapter_id")
    val chapterNumber = text("chapter_number").nullable()
    val mangaTitle = text("manga_title")
    val chapterName = text("chapter_name")
    val outputPath = text("output_path")
    val format = text("format")
    val fileCount = integer("file_count")
    val bytes = long("bytes")
    val origin = text("origin")
    val createdAt = long("created_at")
    val admittedAt = long("admitted_at")
    val sequence = long("sequence")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(downloadId)
        index("download_candidates_group", false, libraryId, chapterKey, sourceId, mangaId, chapterId)
    }
}
