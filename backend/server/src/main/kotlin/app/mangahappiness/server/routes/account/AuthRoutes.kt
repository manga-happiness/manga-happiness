package app.mangahappiness.server.routes.account

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.models.IssuedSession
import app.mangahappiness.application.models.SessionClient
import app.mangahappiness.application.models.SignInResult
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.clientAddress
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.payloads.CurrentUserView
import app.mangahappiness.server.security.SessionCookies
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable

/**
 * First-run setup, sign-in in one or two steps, and sign-out. The session token, the known-device
 * token and the token of a pending code step travel only in their cookies.
 */
fun Route.authRoutes() {
    val components = application.components
    val cookies = SessionCookies(components.publicUrl, components.basePath.cookiePath)

    fun ApplicationCall.client() = SessionClient(clientAddress(), request.headers[HttpHeaders.UserAgent], cookies.deviceToken(this))

    fun ApplicationCall.issue(session: IssuedSession) {
        cookies.issue(this, session.token, session.expiresAt)
        session.deviceToken?.let { cookies.issueDevice(this, it) }
    }

    get("/api/setup") { call.respondFresh(SetupStatus(call.blocking { components.accounts.setup.required() })) }

    post("/api/setup") {
        val credentials = call.receiveJson<CredentialsRequest>()
        val client = call.client()
        val session = call.blocking { components.accounts.setup.complete(credentials.username, credentials.password, client) }
        call.issue(session)
        call.respondFresh(CurrentUserView.of(session.user))
    }

    post("/api/auth/login") {
        val credentials = call.receiveJson<CredentialsRequest>()
        val client = call.client()
        when (val result = call.blocking { components.accounts.authentication.login(credentials.username, credentials.password, client) }) {
            is SignInResult.SignedIn -> {
                call.issue(result.session)
                call.respondFresh(CurrentUserView.of(result.session.user))
            }

            is SignInResult.SecondFactorRequired -> {
                cookies.issueChallenge(call, result.challengeToken, result.expiresAt)
                call.respondFresh(SecondFactorStep("second-factor"))
            }
        }
    }

    post("/api/auth/login/second-factor") {
        val proof = call.receiveJson<SecondFactorProof>()
        val client = call.client()
        val challenge = cookies.challengeToken(call)
        val session =
            try {
                call.blocking { components.accounts.authentication.completeSecondFactor(challenge, proof.code, proof.recoveryCode, client) }
            } catch (failure: AccountFailure) {
                // A step that ended (expired or too many codes) asks for the password again.
                if (failure.code == AccountFailure.INVALID_CREDENTIALS) cookies.clearChallenge(call)
                throw failure
            }
        cookies.clearChallenge(call)
        call.issue(session)
        call.respondFresh(SecondFactorSignIn(CurrentUserView.of(session.user), session.recoveryCodesLeft))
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

/** The answer to a correct password of an account with a second factor: the code step comes next. */
@Serializable
private data class SecondFactorStep(
    val step: String,
)

@Serializable
private class SecondFactorProof(
    val code: String? = null,
    val recoveryCode: String? = null,
) {
    override fun toString(): String = "SecondFactorProof(redacted)"
}

@Serializable
private data class SecondFactorSignIn(
    val user: CurrentUserView,
    val recoveryCodesLeft: Int? = null,
)
