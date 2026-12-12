package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `business_writer` table of the business schema. */
internal object BusinessWriterTable : Table("business_writer") {
    val id = integer("id").autoIncrement()

    override val primaryKey = PrimaryKey(id)
}
