package app.mangahappiness.domain.models.user

/** Fixed roles ordered `reader < curator < admin`; every role holds the permissions of the roles below it. */
enum class
UserRole(
    val wire: String,
) {
    READER("reader"),
    CURATOR("curator"),
    ADMIN("admin"),
    ;

    /** True when this role grants everything [required] grants. */
    fun includes(required: UserRole): Boolean = ordinal >= required.ordinal

    companion object {
        const val INVALID_ROLE = "INVALID_ROLE"

        fun fromWire(value: String): UserRole = entries.firstOrNull { it.wire == value } ?: throw UserRuleViolation(INVALID_ROLE)
    }
}
