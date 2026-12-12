package app.mangahappiness.application.stores

import app.mangahappiness.application.models.ReadingApiKeyOwner
import app.mangahappiness.domain.models.apikey.OpdsKeyOptions
import app.mangahappiness.domain.models.apikey.ReadingApiKey
import app.mangahappiness.domain.models.apikey.ReadingApiKeyScope

/**
 * Personal reading API keys keyed by the SHA-256 hash of their secret; secrets are never stored.
 * Writes share the users' write transaction, so issuing a key cannot race with disabling or
 * removing its owner.
 */
interface ReadingApiKeyStore {
    /**
     * Stores [key] for its owner; fails with `UNAUTHENTICATED` when the owner no longer exists or was
     * disabled, checked in the same transaction as the insert.
     */
    fun issue(
        key: ReadingApiKey,
        secretHash: String,
    )

    /** Every key of [userId], oldest first. */
    fun keys(userId: String): List<ReadingApiKey>

    /** Changes one scope in the owner's write transaction, or returns null if the key is missing. */
    fun setScope(
        userId: String,
        keyId: String,
        scope: ReadingApiKeyScope,
        enabled: Boolean,
    ): ReadingApiKey?

    /** Replaces the OPDS options in the owner's write transaction, or returns null if the key is missing. */
    fun saveOpds(
        userId: String,
        keyId: String,
        options: OpdsKeyOptions,
    ): ReadingApiKey?

    /** Deletes [keyId] when [userId] owns it; false when the user owns no such key. */
    fun revoke(
        userId: String,
        keyId: String,
    ): Boolean

    /** The key with [secretHash] and its owner as stored now, or null when unknown. */
    fun owner(secretHash: String): ReadingApiKeyOwner?
}
