package app.mangahappiness.application.models

/** The outcome of a correct password: a session, or the code step of an account with a second factor. */
sealed interface SignInResult {
    /** A session opened with every factor. */
    class SignedIn(
        val session: IssuedSession,
    ) : SignInResult {
        override fun toString(): String = "SignedIn(${session.user.id}, redacted)"
    }

    /** The password was right; [challengeToken] identifies the code step and travels only in its cookie. */
    class SecondFactorRequired(
        val challengeToken: String,
        val expiresAt: Long,
    ) : SignInResult {
        override fun toString(): String = "SecondFactorRequired(redacted)"
    }
}
