package app.mangahappiness.server.routes.account

import app.mangahappiness.application.models.UserSession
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
import kotlinx.serialization.Serializable

/**
 * The security sections of the account screen: the user's own active sessions and second factor.
 * Sessions are named by their public id only; the second-factor secret is answered only by the
 * setup, and recovery codes only when they are created. Every answer is `no-store`.
 */
fun Route.accountSecurityRoutes() {
    val accounts = application.components.accounts

    get("/api/me/sessions") {
        val session = call.session()
        val sessions = call.blocking { accounts.sessions.sessions(session.user.id) }
        call.respondFresh(sessions.map { SessionView.of(it, current = it.tokenHash == session.tokenHash) })
    }

    delete("/api/me/sessions/{id}") {
        val id = call.pathParameter("id")
        val session = call.session()
        call.blocking { accounts.sessions.end(session.user.id, id) }
        call.respondNoContent(CacheControls.NO_STORE)
    }

    post("/api/me/sessions/end-others") {
        val session = call.session()
        call.blocking { accounts.sessions.endOthers(session.user.id, session.tokenHash) }
        call.respondNoContent(CacheControls.NO_STORE)
    }

    get("/api/me/second-factor") {
        val userId = call.session().user.id
        val status =
            call.blocking {
                val active = accounts.secondFactor.active(userId)
                SecondFactorStatus(active, if (active) accounts.secondFactor.unusedRecoveryCodes(userId) else 0)
            }
        call.respondFresh(status)
    }

    post("/api/me/second-factor/setup") {
        val request = call.receiveJson<PasswordProof>()
        val userId = call.session().user.id
        val enrollment = call.blocking { accounts.secondFactor.startSetup(userId, request.currentPassword) }
        call.respondFresh(SecondFactorSetup(enrollment.secret, enrollment.uri, enrollment.expiresAt))
    }

    post("/api/me/second-factor/confirm") {
        val request = call.receiveJson<CodeProof>()
        val session = call.session()
        val codes = call.blocking { accounts.secondFactor.confirm(session.user.id, session.tokenHash, request.code) }
        call.respondFresh(RecoveryCodes(codes))
    }

    post("/api/me/second-factor/recovery-codes") {
        val request = call.receiveJson<PasswordAndCode>()
        val userId = call.session().user.id
        val codes = call.blocking { accounts.secondFactor.regenerateRecoveryCodes(userId, request.currentPassword, request.code.orEmpty()) }
        call.respondFresh(RecoveryCodes(codes))
    }

    post("/api/me/second-factor/disable") {
        val request = call.receiveJson<PasswordAndCode>()
        val userId = call.session().user.id
        call.blocking { accounts.secondFactor.disable(userId, request.currentPassword, request.code, request.recoveryCode) }
        call.respondNoContent(CacheControls.NO_STORE)
    }
}

@Serializable
private data class SessionView(
    val id: String,
    val createdAt: Long,
    val lastUsedAt: Long,
    val userAgent: String?,
    val clientAddress: String?,
    val current: Boolean,
) {
    companion object {
        fun of(
            session: UserSession,
            current: Boolean,
        ) = SessionView(session.publicId, session.createdAt, session.lastUsedAt, session.userAgent, session.clientAddress, current)
    }
}

@Serializable
private data class SecondFactorStatus(
    val active: Boolean,
    val recoveryCodesLeft: Int,
)

@Serializable
private class SecondFactorSetup(
    val secret: String,
    val uri: String,
    val expiresAt: Long,
) {
    override fun toString(): String = "SecondFactorSetup(redacted)"
}

@Serializable
private class RecoveryCodes(
    val codes: List<String>,
) {
    override fun toString(): String = "RecoveryCodes(redacted)"
}

@Serializable
private class PasswordProof(
    val currentPassword: String,
) {
    override fun toString(): String = "PasswordProof(redacted)"
}

@Serializable
private class CodeProof(
    val code: String,
) {
    override fun toString(): String = "CodeProof(redacted)"
}

@Serializable
private class PasswordAndCode(
    val currentPassword: String,
    val code: String? = null,
    val recoveryCode: String? = null,
) {
    override fun toString(): String = "PasswordAndCode(redacted)"
}
