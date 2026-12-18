package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.isNotNull

/** The `server_library_entries` table of the business schema. */
internal object ServerLibraryEntriesTable : Table("server_library_entries") {
    val id = integer("id").autoIncrement()
    val libraryId = text("library_id")
    val sourceId = text("source_id").nullable()
    val mangaId = text("manga_id").nullable()
    val bindingRevision = long("binding_revision")
    val sourceRevision = text("source_revision").nullable()
    val addedAt = long("added_at")
    val membershipRevision = text("membership_revision")
    val snapshotJson = text("snapshot_json")
    val obtainedAt = long("obtained_at")
    val chaptersObtainedAt = long("chapters_obtained_at").nullable()
    val checkMode = text("check_mode")
    val checkFixedDays = integer("check_fixed_days").nullable()
    val checkIntervalDays = integer("check_interval_days").nullable()
    val predictedReleaseDate = text("predicted_release_date").nullable()
    val removalPending = bool("removal_pending")

    /** The title a migration kept from the previous source, which every later snapshot keeps; `null` uses the source's. */
    val keptTitle = text("kept_title").nullable()

    /** The title the snapshot shows (a kept title included), written with it so searches never parse it. */
    val title = text("title")

    /** Whether the snapshot's work names a cover at its source, written with the snapshot. */
    val sourceCover = bool("source_cover")

    /** `true` Yes, `false` No, `null` inherits from the installed source. */
    val nsfw = bool("nsfw").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(libraryId)
        index("server_unique_library_binding", true, sourceId, mangaId, filterCondition = { sourceId.isNotNull() })
    }
}
