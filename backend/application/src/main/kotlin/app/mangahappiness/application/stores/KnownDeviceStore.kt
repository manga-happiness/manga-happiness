package app.mangahappiness.application.stores

/**
 * Browsers where an account completed a sign-in, by the SHA-256 hash of their device token. They
 * count failed sign-ins apart from the account; the token itself is never stored.
 */
interface KnownDeviceStore {
    /** Whether [deviceHash] signed [userId] in at [since] or later. */
    fun known(
        deviceHash: String,
        userId: String,
        since: Long,
    ): Boolean

    /** Records or renews [deviceHash] for [userId], keeping only the [limit] most recently used of the account. */
    fun remember(
        deviceHash: String,
        userId: String,
        now: Long,
        limit: Int,
    )

    /** Forgets every known device of [userId]. */
    fun forget(userId: String)
}
