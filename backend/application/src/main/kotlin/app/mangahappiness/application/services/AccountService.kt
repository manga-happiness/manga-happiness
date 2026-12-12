package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.PasswordHasher
import app.mangahappiness.application.models.LanguagePreference
import app.mangahappiness.application.models.UserUpdate
import app.mangahappiness.application.stores.NsfwPreferenceStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.user.PasswordPolicy
import app.mangahappiness.domain.models.user.User

/**
 * What every user can do with their own account: read it, change their password, their language
 * and whether lists hide NSFW works by default.
 */
class AccountService(
    private val users: UserStore,
    private val hasher: PasswordHasher,
    private val languages: LanguageSettings,
    private val clock: () -> Long = System::currentTimeMillis,
    private val nsfw: NsfwPreferenceStore? = null,
) {
    fun profile(userId: String): User = users.user(userId) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)

    /**
     * Requires the current password; the session it is changed from ([currentSession], a token hash)
     * continues and every other session of the user ends.
     */
    fun changePassword(
        userId: String,
        currentSession: String,
        currentPassword: String,
        newPassword: String,
    ) {
        PasswordPolicy.validate(newPassword)
        val stored = users.passwordHash(userId) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)
        if (!hasher.matches(currentPassword, stored)) throw AccountFailure(AccountFailure.CURRENT_PASSWORD_INVALID)
        val hash = hasher.hash(newPassword)
        users.update(userId) { target, _ ->
            val now = clock()
            UserUpdate(
                target.copy(updatedAt = now, passwordChangedAt = now),
                passwordHash = hash,
                revokeSessions = true,
                keepSession = currentSession,
            )
        }
    }

    fun language(userId: String): LanguagePreference = languages.read(userId)

    fun saveLanguage(
        userId: String,
        preference: LanguagePreference,
    ): LanguagePreference = languages.save(userId, preference)

    /** Whether lists start hiding NSFW works; on for new and existing accounts. */
    fun hideNsfw(userId: String): Boolean = checkNotNull(nsfw).hideNsfw(userId)

    fun saveHideNsfw(
        userId: String,
        hide: Boolean,
    ): Boolean = hide.also { checkNotNull(nsfw).saveHideNsfw(userId, it) }

    /** Whether OPDS feeds hide NSFW works; on for new and existing accounts, apart from [hideNsfw]. */
    fun hideNsfwOpds(userId: String): Boolean = checkNotNull(nsfw).hideNsfwOpds(userId)

    fun saveHideNsfwOpds(
        userId: String,
        hide: Boolean,
    ): Boolean = hide.also { checkNotNull(nsfw).saveHideNsfwOpds(userId, it) }
}
