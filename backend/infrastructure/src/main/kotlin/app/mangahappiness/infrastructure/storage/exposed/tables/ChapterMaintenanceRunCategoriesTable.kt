package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `chapter_maintenance_run_categories` table of the business schema. */
internal object ChapterMaintenanceRunCategoriesTable : Table("chapter_maintenance_run_categories") {
    val id = integer("id").autoIncrement()
    val runId = text("run_id").references(ChapterMaintenanceRunsTable.runId, onDelete = ReferenceOption.CASCADE)
    val categoryId = text("category_id")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(runId, categoryId)
    }
}
