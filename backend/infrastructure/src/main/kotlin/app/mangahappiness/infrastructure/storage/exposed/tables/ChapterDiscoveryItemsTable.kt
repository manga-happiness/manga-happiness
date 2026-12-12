package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `chapter_discovery_items` table of the business schema. */
internal object ChapterDiscoveryItemsTable : Table("chapter_discovery_items") {
    val id = integer("id").autoIncrement()
    val discoveryId = text("discovery_id").references(ChapterDiscoveriesTable.discoveryId, onDelete = ReferenceOption.CASCADE)
    val chapterId = text("chapter_id")
    val name = text("name")
    val number = text("number").nullable()
    val numberCanonical = text("number_canonical").nullable()
    val outcome = text("outcome").nullable()
    val jobId = text("job_id").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(discoveryId, chapterId)
    }
}
