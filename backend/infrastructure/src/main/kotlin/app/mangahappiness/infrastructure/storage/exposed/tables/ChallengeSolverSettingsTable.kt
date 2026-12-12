package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `challenge_solver_settings` table of the business schema. */
internal object ChallengeSolverSettingsTable : Table("challenge_solver_settings") {
    val id = integer("id").autoIncrement()
    val maxConcurrent = integer("max_concurrent")

    override val primaryKey = PrimaryKey(id)
}
