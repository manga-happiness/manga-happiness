package app.mangahappiness.server.payloads

import app.mangahappiness.application.models.IssuedSession
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import app.mangahappiness.server.security.SessionCookies
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable

/** The signed-in user as every screen sees it; never carries a password or token. */
@Serializable
data class CurrentUserView(
    val id: String,
    val username: String,
    val role: String,
) {
    companion object {
        fun of(user: User) = CurrentUserView(user.id, user.username.value, user.role.wire)
    }
}
