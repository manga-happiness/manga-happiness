package app.mangahappiness.application.stores

import app.mangahappiness.application.models.SecondFactorState

/**
 * The second factor of each account: its TOTP secret, kept encrypted like every reversible secret,
 * and the SHA-256 hashes of its recovery codes. Conditional updates keep a code from being accepted twice.
 */
interface SecondFactorStore {
    fun secondFactor(userId: String): SecondFactorState?

    /** The ids of the accounts whose second factor is active. */
    fun activeUsers(): Set<String>

    /** Starts a setup with [secret], replacing a pending one; refused (false) while one is active. */
    fun startSetup(
        userId: String,
        secret: ByteArray,
        now: Long,
    ): Boolean

    /**
     * Activates the pending setup started at [startedAt] with the first accepted [step] and the
     * [recoveryCodeHashes]; false when it is no longer that pending setup.
     */
    fun confirm(
        userId: String,
        startedAt: Long,
        step: Long,
        now: Long,
        recoveryCodeHashes: List<String>,
    ): Boolean

    /** Records [step] as the last accepted one when it comes after the stored one; false otherwise. */
    fun acceptStep(
        userId: String,
        step: Long,
    ): Boolean

    /** Marks the unused recovery code [codeHash] of [userId] as used; false when there is none. */
    fun useRecoveryCode(
        userId: String,
        codeHash: String,
        now: Long,
    ): Boolean

    fun unusedRecoveryCodes(userId: String): Int

    fun replaceRecoveryCodes(
        userId: String,
        codeHashes: List<String>,
    )

    /**
     * Removes the secret and the recovery codes of [userId]; with [revokeAccess] also every session
     * and known device of the account, in the same transaction.
     */
    fun remove(
        userId: String,
        revokeAccess: Boolean,
    )
}
