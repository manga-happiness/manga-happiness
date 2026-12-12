package app.mangahappiness.application

/** Typed failures of setup, sign-in, sessions and user management; [code] is a stable public code. */
class AccountFailure(
    val code: String,
    /** Seconds until another sign-in attempt is evaluated, for [TOO_MANY_ATTEMPTS]. */
    val retryAfterSeconds: Long? = null,
) : RuntimeException("User accounts: $code") {
    companion object {
        const val SETUP_REQUIRED = "SETUP_REQUIRED"
        const val SETUP_ALREADY_COMPLETED = "SETUP_ALREADY_COMPLETED"
        const val INVALID_CREDENTIALS = "INVALID_CREDENTIALS"
        const val TOO_MANY_ATTEMPTS = "TOO_MANY_ATTEMPTS"
        const val UNAUTHENTICATED = "UNAUTHENTICATED"
        const val FORBIDDEN = "FORBIDDEN"
        const val USERNAME_TAKEN = "USERNAME_TAKEN"
        const val USER_NOT_FOUND = "USER_NOT_FOUND"
        const val CURRENT_PASSWORD_INVALID = "CURRENT_PASSWORD_INVALID"
        const val API_KEY_NOT_FOUND = "API_KEY_NOT_FOUND"
    }
}
