package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.case
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.intLiteral

/** The `chapter_maintenance_runs` table of the business schema. */
internal object ChapterMaintenanceRunsTable : Table("chapter_maintenance_runs") {
    val id = integer("id").autoIncrement()
    val runId = text("run_id")
    val kind = text("kind")
    val imageFormat = text("image_format").nullable()
    val imageQuality = integer("image_quality").nullable()
    val imageSourceFormats = text("image_source_formats").nullable()
    val containerFormat = text("container_format").nullable()
    val state = text("state")
    val total = integer("total")
    val converted = integer("converted")
    val already = integer("already")
    val failed = integer("failed")
    val revision = long("revision")
    val startedAt = long("started_at")
    val finishedAt = long("finished_at").nullable()
    val requestedBy = text("requested_by").nullable()

    /** The states of an active run; the partial unique index allows one such row across every kind. */
    val activeStates = listOf("RUNNING", "CANCELLING")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(runId)
        index(
            "one_active_chapter_maintenance",
            true,
            functions = listOf(case().When(state inList activeStates, intLiteral(1)).Else(intLiteral(0))),
            filterCondition = { state inList activeStates },
        )
    }
}
