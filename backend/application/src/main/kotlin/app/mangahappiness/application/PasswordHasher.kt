package app.mangahappiness.application

/** Slow salted password hashing; plain passwords never leave the calling use case. */
interface PasswordHasher {
    fun hash(password: String): String

    fun matches(
        password: String,
        hash: String,
    ): Boolean
}
