package app.mangahappiness.application.stores

import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.domain.models.mihon.MihonCredential
import app.mangahappiness.domain.models.mihon.MihonImportKind
import app.mangahappiness.domain.models.mihon.MihonImportSession
import app.mangahappiness.domain.models.mihon.MihonImportWork

/**
 * Durable Mihon import sessions with their works and, for personal sessions, the tracker
 * credentials found in the file, encrypted and bound to their session row. Deleting a session
 * deletes its works and credentials in the same transaction.
 */
interface MihonImportStore {
    fun create(
        session: MihonImportSession,
        works: List<MihonImportWork>,
        credentials: Map<String, TrackerCredentials>,
    )

    fun session(id: String): MihonImportSession?

    /** The newest session of [owner] of this [kind]. */
    fun latest(
        owner: String,
        kind: MihonImportKind,
    ): MihonImportSession?

    /** Sessions still in an open step, to continue after a restart. */
    fun open(): List<MihonImportSession>

    /** Sessions whose expiry passed at [now]. */
    fun expired(now: Long): List<MihonImportSession>

    /** Saves the session when its stored revision is [session]`.revision - 1`; false otherwise. */
    fun update(session: MihonImportSession): Boolean

    fun works(sessionId: String): List<MihonImportWork>

    fun work(
        sessionId: String,
        key: Int,
    ): MihonImportWork?

    /** Replaces the given works of the session by key. */
    fun saveWorks(
        sessionId: String,
        works: List<MihonImportWork>,
    )

    /** Consolidates equivalent entries during conversion, preserving one review row. */
    fun mergeWorks(
        sessionId: String,
        work: MihonImportWork,
        mergedKeys: List<Int>,
    )

    fun delete(sessionId: String)

    fun credentials(sessionId: String): List<MihonCredential>

    /** The decrypted credential of [provider], kept only in this session. */
    fun credential(
        sessionId: String,
        provider: String,
    ): TrackerCredentials?

    fun saveCredential(
        sessionId: String,
        credential: MihonCredential,
    )

    /** Deletes every credential of the session, after confirmation, cancellation or expiry. */
    fun deleteCredentials(sessionId: String)
}
