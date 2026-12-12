package app.mangahappiness.application.stores

import app.mangahappiness.application.models.Reading

/**
 * In-memory readings and the verifications they met, each owned by one user. Readings expire after
 * the catalog details TTL without use and are all lost on restart.
 */
interface ReadingStore {
    fun save(
        reading: Reading,
        ttlMillis: Long,
    )

    /** The reading when it exists, has not expired and belongs to [userId]; its expiry slides on use. */
    fun reading(
        id: String,
        userId: String,
        ttlMillis: Long,
    ): Reading?

    fun rememberVerification(
        userId: String,
        verificationId: String,
        ttlMillis: Long,
    )

    fun ownsVerification(
        userId: String,
        verificationId: String,
    ): Boolean

    /** Operation ids of requests left pending by a verification, so continuing reuses them. */
    fun pendingOperation(key: String): String?

    fun savePendingOperation(
        key: String,
        operationId: String,
        ttlMillis: Long,
    )

    fun clearPendingOperation(
        key: String,
        operationId: String,
    )
}
