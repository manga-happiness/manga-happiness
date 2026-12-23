package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq

/** The `chapter_check_runs` table of the business schema. */
internal object ChapterCheckRunsTable : Table("chapter_check_runs") {
    val id = integer("id").autoIncrement()
    val runId = text("run_id")
    val origin = text("origin")
    val libraryId = text("library_id").nullable()
    val state = text("state")
    val startedAt = long("started_at")
    val finishedAt = long("finished_at").nullable()
    val scope = text("scope")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(runId)
        index("one_running_chapter_check", true, state, filterCondition = { state eq "RUNNING" })
    }
}
