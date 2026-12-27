package app.mangahappiness.server.routes.account

import app.mangahappiness.domain.models.user.User
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/** Administrator user management; there is no self-registration. */
fun Route.userRoutes() {
    val users = application.components.accounts.userManagement

    val secondFactor = application.components.accounts.secondFactor

    get("/api/users") {
        val (list, active) = call.blocking { users.list() to secondFactor.activeUsers() }
        call.respondFresh(list.map { UserView.of(it, it.id in active) })
    }

    post("/api/users") {
        val request = call.receiveJson<UserCreationRequest>()
        call.respondFresh(UserView.of(call.blocking { users.create(request.username, request.password, request.role) }, false))
    }

    // Changes either the role or the enabled state, one atomic change checked against the last administrator.
    put("/api/users/{id}") {
        val id = call.pathParameter("id")
        val request = call.receiveJson<UserChangeRequest>()
        require((request.role == null) != (request.disabled == null))
        val user = call.blocking { request.role?.let { users.changeRole(id, it) } ?: users.setDisabled(id, checkNotNull(request.disabled)) }
        call.respondFresh(UserView.of(user, call.blocking { secondFactor.active(user.id) }))
    }

    post("/api/users/{id}/password") {
        val id = call.pathParameter("id")
        val request = call.receiveJson<PasswordResetRequest>()
        val actor = call.session()
        call.blocking { users.resetPassword(id, request.password, actor.user.id, actor.tokenHash) }
        call.respondNoContent(CacheControls.NO_STORE)
    }

    // Turns off another account's second factor (a lost phone); its sessions end and its devices are forgotten.
    delete("/api/users/{id}/second-factor") {
        val id = call.pathParameter("id")
        call.blocking { secondFactor.disableForUser(id) }
        call.respondNoContent(CacheControls.NO_STORE)
    }

    delete("/api/users/{id}") {
        val id = call.pathParameter("id")
        call.blocking { users.remove(id) }
        call.respondNoContent(CacheControls.NO_STORE)
    }
}

@Serializable
private class UserCreationRequest(
    val username: String,
    val password: String,
    val role: String,
) {
    override fun toString(): String = "UserCreationRequest(redacted)"
}

@Serializable
private data class UserChangeRequest(
    val role: String? = null,
    val disabled: Boolean? = null,
)

@Serializable
private class PasswordResetRequest(
    val password: String,
) {
    override fun toString(): String = "PasswordResetRequest(redacted)"
}

@Serializable
private data class UserView(
    val id: String,
    val username: String,
    val role: String,
    val disabled: Boolean,
    val createdAt: Long,
    val secondFactor: Boolean,
) {
    companion object {
        fun of(
            user: User,
            secondFactor: Boolean,
        ) = UserView(user.id, user.username.value, user.role.wire, user.disabled, user.createdAt, secondFactor)
    }
}
