package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.PasswordHasher
import app.mangahappiness.application.models.SecondFactorEnrollment
import app.mangahappiness.application.stores.SecondFactorStore
import app.mangahappiness.application.stores.UserSessionStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.services.SecondFactorBusinessService
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.HexFormat

/**
 * The optional second factor of each account: a TOTP of an authenticator app plus one-use recovery
 * codes. Setting it up needs the current password and is active only after a first valid code;
 * activating it ends the account's other sessions. Turning it off needs the password and a code
 * (or a recovery code); an administrator may turn it off for another account, which ends that
 * account's sessions and forgets its known devices. Secrets and codes never leave in messages.
 */
class SecondFactorService(
    private val users: UserStore,
    private val store: SecondFactorStore,
    private val sessions: UserSessionStore,
    private val hasher: PasswordHasher,
    /** The host of the public address, which names the account in authenticator apps. */
    private val host: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    fun active(userId: String): Boolean = store.secondFactor(userId)?.active == true

    /** The ids of the accounts with an active second factor, for the user list. */
    fun activeUsers(): Set<String> = store.activeUsers()

    /** Starts a setup after checking [currentPassword]; a pending setup lasts [SETUP_LIFETIME_MS]. */
    fun startSetup(
        userId: String,
        currentPassword: String,
    ): SecondFactorEnrollment {
        val user = users.user(userId) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)
        requirePassword(userId, currentPassword)
        val secret = ByteArray(SecondFactorBusinessService.SECRET_BYTES).also(random::nextBytes)
        val now = clock()
        if (!store.startSetup(userId, secret, now)) throw AccountFailure(AccountFailure.SECOND_FACTOR_ACTIVE)
        return SecondFactorEnrollment(
            SecondFactorBusinessService.base32(secret),
            SecondFactorBusinessService.uri(secret, user.username.value, host),
            now + SETUP_LIFETIME_MS,
        )
    }

    /**
     * Activates the pending setup with the first [code] of the app and returns the recovery codes,
     * shown once; every other session of the account ends and [currentSession] (a token hash) continues.
     */
    fun confirm(
        userId: String,
        currentSession: String,
        code: String,
    ): List<String> {
        val state = store.secondFactor(userId) ?: throw AccountFailure(AccountFailure.SECOND_FACTOR_SETUP_EXPIRED)
        if (state.active) throw AccountFailure(AccountFailure.SECOND_FACTOR_ACTIVE)
        val now = clock()
        if (now - state.startedAt > SETUP_LIFETIME_MS) throw AccountFailure(AccountFailure.SECOND_FACTOR_SETUP_EXPIRED)
        val step =
            SecondFactorBusinessService.acceptedStep(state.secret, code, now, null)
                ?: throw AccountFailure(AccountFailure.INVALID_SECOND_FACTOR)
        val codes = recoveryCodes()
        if (!store.confirm(userId, state.startedAt, step, now, codes.map(::recoveryHash))) {
            throw AccountFailure(AccountFailure.SECOND_FACTOR_SETUP_EXPIRED)
        }
        sessions.closeOthers(userId, currentSession)
        return codes
    }

    /** New recovery codes after the password and a code of the app; the previous ones stop working. */
    fun regenerateRecoveryCodes(
        userId: String,
        currentPassword: String,
        code: String,
    ): List<String> {
        requirePassword(userId, currentPassword)
        if (!active(userId)) throw AccountFailure(AccountFailure.SECOND_FACTOR_NOT_ACTIVE)
        if (!acceptCode(userId, code)) throw AccountFailure(AccountFailure.INVALID_SECOND_FACTOR)
        val codes = recoveryCodes()
        store.replaceRecoveryCodes(userId, codes.map(::recoveryHash))
        return codes
    }

    /** Turns the account's own second factor off after the password and a code or a recovery code. */
    fun disable(
        userId: String,
        currentPassword: String,
        code: String?,
        recoveryCode: String?,
    ) {
        requirePassword(userId, currentPassword)
        if (!active(userId)) throw AccountFailure(AccountFailure.SECOND_FACTOR_NOT_ACTIVE)
        if (!verify(userId, code, recoveryCode)) throw AccountFailure(AccountFailure.INVALID_SECOND_FACTOR)
        store.remove(userId, revokeAccess = false)
    }

    /** An administrator turns off the second factor of [userId]: its sessions end and its devices are forgotten. */
    fun disableForUser(userId: String) {
        users.user(userId) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)
        if (!active(userId)) throw AccountFailure(AccountFailure.SECOND_FACTOR_NOT_ACTIVE)
        store.remove(userId, revokeAccess = true)
    }

    /**
     * Whether [code] (of the app) or [recoveryCode] proves the second factor of [userId]; an accepted
     * code or recovery code never works again.
     */
    fun verify(
        userId: String,
        code: String?,
        recoveryCode: String?,
    ): Boolean =
        when {
            code != null -> {
                acceptCode(userId, code)
            }

            recoveryCode != null -> {
                val normalized = SecondFactorBusinessService.normalizedRecoveryCode(recoveryCode)
                normalized != null && store.useRecoveryCode(userId, sha256(normalized), clock())
            }

            else -> {
                false
            }
        }

    fun unusedRecoveryCodes(userId: String): Int = store.unusedRecoveryCodes(userId)

    private fun acceptCode(
        userId: String,
        code: String,
    ): Boolean {
        val state = store.secondFactor(userId)?.takeIf { it.active } ?: return false
        val step = SecondFactorBusinessService.acceptedStep(state.secret, code, clock(), state.lastStep) ?: return false
        return store.acceptStep(userId, step)
    }

    private fun requirePassword(
        userId: String,
        password: String,
    ) {
        val stored = users.passwordHash(userId) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)
        if (!hasher.matches(password, stored)) throw AccountFailure(AccountFailure.CURRENT_PASSWORD_INVALID)
    }

    private fun recoveryCodes(): List<String> =
        List(SecondFactorBusinessService.RECOVERY_CODES) {
            SecondFactorBusinessService.recoveryCode(IntArray(SecondFactorBusinessService.RECOVERY_CODE_LENGTH) { random.nextInt(32) })
        }

    private fun recoveryHash(code: String): String = sha256(checkNotNull(SecondFactorBusinessService.normalizedRecoveryCode(code)))

    private fun sha256(value: String): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))

    companion object {
        const val SETUP_LIFETIME_MS = 15L * 60 * 1000
    }
}
