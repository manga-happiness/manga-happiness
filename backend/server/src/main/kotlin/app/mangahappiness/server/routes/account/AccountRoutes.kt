package app.mangahappiness.server.routes.account

import app.mangahappiness.application.models.LanguagePreference
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import app.mangahappiness.server.payloads.CurrentUserView
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/** The signed-in user's identity, language, OPDS preference and password. */
fun Route.accountRoutes() {
    val account = application.components.accounts.account

    get("/api/me") {
        val userId = call.session().user.id
        call.respondFresh(CurrentUserView.of(call.blocking { account.profile(userId) }))
    }

    get("/api/me/language") {
        val userId = call.session().user.id
        call.respondFresh(LanguagePreferenceView.of(call.blocking { account.language(userId) }))
    }

    put("/api/me/language") {
        val preference = LanguagePreference(call.receiveJson<LanguagePreferenceView>().language)
        val userId = call.session().user.id
        call.respondFresh(LanguagePreferenceView.of(call.blocking { account.saveLanguage(userId, preference) }))
    }

    get("/api/me/nsfw-preference") {
        val userId = call.session().user.id
        call.respondFresh(OpdsNsfwPreference(call.blocking { account.hideNsfwOpds(userId) }))
    }

    put("/api/me/nsfw-preference") {
        val body = call.receiveJson<OpdsNsfwPreference>()
        val userId = call.session().user.id
        call.respondFresh(OpdsNsfwPreference(call.blocking { account.saveHideNsfwOpds(userId, body.hideNsfwOpds) }))
    }

    put("/api/me/password") {
        val change = call.receiveJson<PasswordChangeRequest>()
        val session = call.session()
        call.blocking { account.changePassword(session.user.id, session.tokenHash, change.currentPassword, change.newPassword) }
        call.respondNoContent(CacheControls.NO_STORE)
    }
}

@Serializable
private class PasswordChangeRequest(
    val currentPassword: String,
    val newPassword: String,
) {
    override fun toString(): String = "PasswordChangeRequest(redacted)"
}

@Serializable
private data class OpdsNsfwPreference(
    val hideNsfwOpds: Boolean,
)

@Serializable
private data class LanguagePreferenceView(
    val language: String,
) {
    companion object {
        fun of(value: LanguagePreference) = LanguagePreferenceView(value.language)
    }
}
