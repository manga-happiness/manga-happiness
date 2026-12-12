package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `chapter_discoveries` table of the business schema. */
internal object ChapterDiscoveriesTable : Table("chapter_discoveries") {
    val id = integer("id").autoIncrement()
    val discoveryId = text("discovery_id")
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE)
    val origin = text("origin")
    val runId = text("run_id").nullable()
    val discoveredAt = long("discovered_at")
    val automationState = text("automation_state")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(discoveryId)
        index("chapter_discoveries_pending", false, automationState, discoveredAt)
    }
}
