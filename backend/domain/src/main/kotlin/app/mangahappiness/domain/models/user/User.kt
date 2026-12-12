package app.mangahappiness.domain.models.user

/** A person allowed to sign in. [id] is the public UUID used in every contract. */
data class User(
    val id: String,
    val username: Username,
    val role: UserRole,
    val disabled: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val passwordChangedAt: Long,
) {
    val activeAdministrator: Boolean get() = role == UserRole.ADMIN && !disabled
}
