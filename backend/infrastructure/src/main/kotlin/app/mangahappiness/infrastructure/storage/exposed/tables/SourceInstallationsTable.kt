package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `source_installations` table of the business schema. */
internal object SourceInstallationsTable : Table("source_installations") {
    val id = integer("id").autoIncrement()
    val sourceId = text("source_id")
    val revision = text("revision")
    val repositoryId = text("repository_id").references(SourceRepositoriesTable.externalId, onDelete = ReferenceOption.SET_NULL).nullable()
    val originKind = text("origin_kind")
    val originUrl = text("origin_url").nullable()
    val packageJson = text("package_json")
    val version = text("version")
    val hash = text("hash")
    val installedAt = long("installed_at")
    val status = text("status")
    val operationId = text("operation_id").nullable()
    val errorCode = text("error_code").nullable()

    /** The installed revision's own `nsfw`, written with [packageJson]. */
    val nsfw = bool("nsfw")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(sourceId)
        index("source_installations_package_hash", false, hash)
    }
}
