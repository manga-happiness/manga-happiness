package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.PasswordHasher
import app.mangahappiness.application.models.IssuedSession
import app.mangahappiness.application.models.SessionClient
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.user.PasswordPolicy
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import java.util.UUID

/**
 * First-run setup: while no user exists, only the first administrator can be created. Once a
 * user exists setup stays completed, since the last enabled administrator cannot be removed.
 */
class SetupService(
    private val users: UserStore,
    private val hasher: PasswordHasher,
    private val authentication: AuthenticationService,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ids: () -> String = { UUID.randomUUID().toString() },
) {
    @Volatile private var completed = false

    fun required(): Boolean {
        if (completed) return false
        return (!users.hasUsers()).also { if (!it) completed = true }
    }

    /** Creates the first administrator and signs it in; fails with `SETUP_ALREADY_COMPLETED` otherwise. */
    fun complete(
        username: String,
        password: String,
        client: SessionClient = SessionClient(""),
    ): IssuedSession {
        if (!required()) throw AccountFailure(AccountFailure.SETUP_ALREADY_COMPLETED)
        val name = Username.parse(username)
        PasswordPolicy.validate(password)
        val hash = hasher.hash(password)
        val now = clock()
        val administrator = User(ids(), name, UserRole.ADMIN, false, now, now, now)
        val created = users.createFirst(administrator, hash)
        completed = true
        if (!created) throw AccountFailure(AccountFailure.SETUP_ALREADY_COMPLETED)
        return authentication.open(administrator, client)
    }
}
