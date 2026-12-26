package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `challenge_solvers` table of the business schema. */
internal object ChallengeSolversTable : Table("challenge_solvers") {
    val id = integer("id").autoIncrement()
    val stableKey = text("stable_key")
    val position = integer("position")
    val name = text("name")
    val enabled = bool("enabled")
    val url = text("url")
    val timeoutSeconds = integer("timeout_seconds")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(stableKey)
        uniqueIndex(position)
    }
}
