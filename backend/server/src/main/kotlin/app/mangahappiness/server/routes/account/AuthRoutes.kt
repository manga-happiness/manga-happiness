package app.mangahappiness.server.routes.account

import app.mangahappiness.application.models.IssuedSession
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.clientAddress
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import app.mangahappiness.server.payloads.CurrentUserView
import app.mangahappiness.server.security.SessionCookies
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable

/** First-run setup, sign-in and sign-out. The session token travels only in the cookie. */
fun Route.authRoutes() {
    val components = application.components
    val cookies = SessionCookies(components.publicUrl, components.basePath.cookiePath)

    suspend fun ApplicationCall.signedIn(session: IssuedSession) {
        cookies.issue(this, session.token, session.expiresAt)
        respondFresh(CurrentUserView.of(session.user))
    }

    get("/api/setup") { call.respondFresh(SetupStatus(call.blocking { components.accounts.setup.required() })) }

    post("/api/setup") {
        val credentials = call.receiveJson<CredentialsRequest>()
        call.signedIn(call.blocking { components.accounts.setup.complete(credentials.username, credentials.password) })
    }

    post("/api/auth/login") {
        val credentials = call.receiveJson<CredentialsRequest>()
        val address = call.clientAddress()
        call.signedIn(call.blocking { components.accounts.authentication.login(credentials.username, credentials.password, address) })
    }

    post("/api/auth/logout") {
        val token = cookies.token(call)
        call.blocking { components.accounts.authentication.logout(token) }
        cookies.clear(call)
        call.respondNoContent(CacheControls.NO_STORE)
    }
}

@Serializable
private class CredentialsRequest(
    val username: String,
    val password: String,
) {
    override fun toString(): String = "CredentialsRequest(redacted)"
}

@Serializable
private data class SetupStatus(
    val required: Boolean,
)
