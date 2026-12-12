package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `chapter_maintenance_items` table of the business schema. */
internal object ChapterMaintenanceItemsTable : Table("chapter_maintenance_items") {
    val id = integer("id").autoIncrement()
    val runId = text("run_id").references(ChapterMaintenanceRunsTable.runId, onDelete = ReferenceOption.CASCADE)
    val downloadId = text("download_id")
    val position = integer("position")
    val outcome = text("outcome")
    val code = text("code").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(runId, position)
        uniqueIndex(runId, downloadId)
        index("chapter_maintenance_items_pending", false, runId, outcome, position)
    }
}
