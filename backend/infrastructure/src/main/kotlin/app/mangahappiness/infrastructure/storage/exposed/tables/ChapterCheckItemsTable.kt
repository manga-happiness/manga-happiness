package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `chapter_check_items` table of the business schema. */
internal object ChapterCheckItemsTable : Table("chapter_check_items") {
    val id = integer("id").autoIncrement()
    val runId = text("run_id").references(ChapterCheckRunsTable.runId, onDelete = ReferenceOption.CASCADE)
    val libraryId = text("library_id")
    val title = text("title")
    val sourceId = text("source_id")
    val outcome = text("outcome")
    val reason = text("reason").nullable()
    val discovered = integer("discovered")
    val checkedAt = long("checked_at")

    override val primaryKey = PrimaryKey(id)

    init {
        index("chapter_check_items_run", false, runId, outcome)
    }
}
