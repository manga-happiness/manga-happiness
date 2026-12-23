package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `mihon_import_works` table of the business schema. */
internal object MihonImportWorksTable : Table("mihon_import_works") {
    val id = integer("id").autoIncrement()
    val sessionId = text("session_id").references(MihonImportSessionsTable.publicId, onDelete = ReferenceOption.CASCADE)
    val position = integer("position")
    val upstreamSource = text("upstream_source")
    val upstreamUrl = text("upstream_url")
    val title = text("title")
    val state = text("state")
    val reason = text("reason").nullable()
    val target = text("target").nullable()
    val manual = integer("manual")
    val personal = text("personal")
    val result = text("result").nullable()
    val reviewGroup = integer("review_group").nullable()

    /** The customized name, description and alternative names a server import applies to a new work, as JSON. */
    val customization = text("customization").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(sessionId, position)
    }
}
