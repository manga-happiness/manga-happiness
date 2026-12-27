package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.lowerCase

/** The `users` table of the business schema. */
internal object UsersTable : Table("users") {
    val id = integer("id").autoIncrement()
    val publicId = text("public_id")
    val username = text("username")
    val passwordHash = text("password_hash")
    val role = text("role")
    val disabled = integer("disabled")
    val language = text("language")
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
    val passwordChangedAt = long("password_changed_at")
    private val legacyHideNsfw = bool("hide_nsfw").databaseGenerated()
    val hideNsfwOpds = bool("hide_nsfw_opds")
    val secondFactorSecret = text("second_factor_secret").nullable()
    val secondFactorStartedAt = long("second_factor_started_at").nullable()
    val secondFactorConfirmedAt = long("second_factor_confirmed_at").nullable()
    val secondFactorLastStep = long("second_factor_last_step").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(publicId)
        index("users_username_key", true, functions = listOf(username.lowerCase()))
    }
}
