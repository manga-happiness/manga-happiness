package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.notInList

/** The `jobs` table of the business schema. */
internal object JobsTable : Table("jobs") {
    val id = integer("id").autoIncrement()
    val externalId = text("external_id")
    val sourceId = text("source_id")
    val mangaId = text("manga_id")
    val chapterId = text("chapter_id")
    val mangaTitle = text("manga_title")
    val chapterName = text("chapter_name")
    val referenceJson = text("reference_json")
    val saveCbz = integer("save_cbz")
    val splitTall = integer("split_tall")
    val splitTarget = integer("split_target")
    val imageFormat = text("image_format").nullable()
    val imageQuality = integer("image_quality").nullable()
    val imageSourceFormats = text("image_source_formats").nullable()
    val status = text("status")
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
    val operationId = text("operation_id").nullable()
    val sessionId = text("session_id").nullable()
    val interventionId = text("intervention_id").nullable()
    val errorCode = text("error_code").nullable()
    val warning = text("warning").nullable()
    val sourcePageCount = integer("source_page_count")
    val outputFileCount = integer("output_file_count")
    val revision = long("revision")
    val failures = integer("failures")
    val nextAttemptAt = long("next_attempt_at")
    val refreshPages = integer("refresh_pages")
    val sourceRevision = text("source_revision").nullable()
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.SET_NULL).nullable()
    val mangaSnapshotJson = text("manga_snapshot_json").nullable()
    val chapterNumber = text("chapter_number").nullable()
    val discoveryId = text("discovery_id").nullable()
    val origin = text("origin")
    val chapterKey = text("chapter_key").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(externalId)
        index("jobs_chapter_key", false, libraryId, chapterKey)
        index("jobs_chapter_number", false, sourceId, mangaId, chapterNumber)
        index("jobs_status", false, status)
        index("jobs_with_operation", false, operationId, filterCondition = { operationId.isNotNull() })
        index("unique_active_chapter", true, sourceId, mangaId, chapterId, filterCondition = {
            status notInList
                listOf("COMPLETED", "COMPLETED_WITH_WARNING", "FAILED", "CANCELLED")
        })
    }
}
