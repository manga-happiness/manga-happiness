package app.mangahappiness.domain.models.user

/** A user account rule rejected a change; [code] is a stable public error code. */
class UserRuleViolation(
    val code: String,
) : RuntimeException("User account rule: $code")
