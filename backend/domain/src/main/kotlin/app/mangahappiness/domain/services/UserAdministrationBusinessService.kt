package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRuleViolation

/** Rules over the set of users that a single change must keep. */
object UserAdministrationBusinessService {
    const val LAST_ADMINISTRATOR = "LAST_ADMINISTRATOR"

    /**
     * Rejects replacing the user [targetId] by [after] (null removes it) when that would leave no
     * enabled administrator, including an administrator acting on their own account.
     */
    fun requireActiveAdministrator(
        users: Collection<User>,
        targetId: String,
        after: User?,
    ) {
        val remaining = users.filter { it.id != targetId } + listOfNotNull(after)
        if (users.any(User::activeAdministrator) && remaining.none(User::activeAdministrator)) {
            throw UserRuleViolation(LAST_ADMINISTRATOR)
        }
    }
}
