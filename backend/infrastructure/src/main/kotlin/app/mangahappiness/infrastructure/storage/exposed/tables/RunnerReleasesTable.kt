package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq

/** The `runner_releases` table of the business schema. */
internal object RunnerReleasesTable : Table("runner_releases") {
    val id = integer("id").autoIncrement()
    val version = text("version")
    val sha256 = text("sha256")
    val state = text("state")
    val downloadedAt = long("downloaded_at")
    val activatedAt = long("activated_at").nullable()
    val previousSha256 = text("previous_sha256").nullable()
    val workedAt = long("worked_at").nullable()
    val rejectedAt = long("rejected_at").nullable()
    val rejectionReason = text("rejection_reason").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(sha256)
        index("runner_releases_one_active", true, state, filterCondition = { state eq "ACTIVE" })
    }
}
