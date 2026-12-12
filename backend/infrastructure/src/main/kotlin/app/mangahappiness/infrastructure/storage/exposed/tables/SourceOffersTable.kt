package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `source_offers` table of the business schema. */
internal object SourceOffersTable : Table("source_offers") {
    val id = integer("id").autoIncrement()
    val externalId = text("external_id")
    val repositoryId = text("repository_id").references(SourceRepositoriesTable.externalId, onDelete = ReferenceOption.CASCADE)
    val sourceId = text("source_id")
    val catalogRevision = long("catalog_revision")
    val obtainedAt = long("obtained_at")
    val packageJson = text("package_json")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(repositoryId, sourceId)
        uniqueIndex(externalId)
    }
}
