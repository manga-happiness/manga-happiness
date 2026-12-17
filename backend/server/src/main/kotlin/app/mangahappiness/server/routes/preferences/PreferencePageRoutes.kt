package app.mangahappiness.server.routes.preferences

import app.mangahappiness.application.models.LanguagePreference
import app.mangahappiness.domain.models.apikey.ReadingApiKeyScope
import app.mangahappiness.domain.models.tracker.TrackerLibrarySync
import app.mangahappiness.server.http.InvalidRequest
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.session
import app.mangahappiness.server.payloads.OpdsOptionsView
import app.mangahappiness.server.payloads.ReadingApiKeyView
import app.mangahappiness.server.payloads.TrackerConnectionView
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

/**
 * The editable pages of "Preferências", each written by its single "Salvar" in one business
 * transaction, only for the signed-in account. Items of another account, or that no longer exist,
 * refuse the whole page; items the request leaves out stay as they are.
 */
internal fun Route.preferencePageRoutes() {
    val components = application.components
    val account = components.accounts.account
    val keys = components.accounts.readingApiKeys
    val library = components.library.personalLibrary
    val trackers = components.trackers.service
    val persistence = components.persistence

    route("/api/me/preferences/pages") {
        put("/interface") {
            val body = call.receiveJson<InterfacePage>()
            val language = LanguagePreference(body.language)
            val user = call.session().user.id
            call.respondFresh(InterfacePage(call.blocking { account.saveLanguage(user, language).language }))
        }
        put("/library") {
            val body = call.receiveJson<LibraryPage>()
            val owner = call.session().user.id
            call.respondFresh(
                call.blocking {
                    persistence.writePageSettings {
                        library.setAutoAdd(owner, body.autoAdd)
                        val categories = library.setDefaultCategories(owner, body.defaultCategoryIds.toSet())
                        LibraryPage(library.autoAdd(owner), categories.sorted())
                    }
                },
            )
        }
        put("/trackers") {
            val body = call.receiveJson<TrackersPage>()
            if (body.connections
                    .map(ConnectionEdit::id)
                    .toSet()
                    .size != body.connections.size
            ) {
                throw InvalidRequest()
            }
            val periods = body.connections.associate { edit -> edit.id to edit.librarySync?.let(TrackerLibrarySync::fromWire) }
            val user = call.session().user.id
            call.respondFresh(
                call.blocking {
                    persistence.writePageSettings {
                        for (edit in body.connections) {
                            trackers.updateTriggers(user, edit.id, edit.sendOnRead, edit.syncOnOpen, periods.getValue(edit.id))
                        }
                        TrackersResult(trackers.connections(user).map(TrackerConnectionView::of))
                    }
                },
            )
        }
        put("/api-keys") {
            val body = call.receiveJson<ApiKeysPage>()
            if (body.keys
                    .map(KeyEdit::id)
                    .toSet()
                    .size != body.keys.size
            ) {
                throw InvalidRequest()
            }
            val scopes = body.keys.associate { edit -> edit.id to edit.scopes.mapTo(linkedSetOf(), ReadingApiKeyScope::fromWire) }
            for (edit in body.keys) {
                if (edit.opds != null && ReadingApiKeyScope.OPDS !in scopes.getValue(edit.id)) throw InvalidRequest()
            }
            val user = call.session().user
            call.respondFresh(
                call.blocking {
                    persistence.writePageSettings {
                        val current = keys.list(user.id).associateBy { it.id }
                        for (edit in body.keys) {
                            val stored = current[edit.id]
                            val wanted = scopes.getValue(edit.id)
                            for (scope in ReadingApiKeyScope.entries) {
                                if (stored == null || (scope in stored.scopes) != (scope in wanted)) {
                                    keys.setScope(user.id, edit.id, scope.wire, scope in wanted)
                                }
                            }
                            edit.opds?.let { keys.saveOpds(user.id, user.role, edit.id, it.options()) }
                        }
                        val hide = account.saveHideNsfwOpds(user.id, body.hideNsfwOpds)
                        ApiKeysResult(hide, keys.list(user.id).map(ReadingApiKeyView::of))
                    }
                },
            )
        }
    }
}

@Serializable
private data class InterfacePage(
    val language: String,
)

@Serializable
private data class LibraryPage(
    val autoAdd: Boolean,
    val defaultCategoryIds: List<String>,
)

@Serializable
private data class ConnectionEdit(
    val id: String,
    val sendOnRead: Boolean,
    val syncOnOpen: Boolean,
    /** Absent keeps the current period. */
    val librarySync: String? = null,
)

@Serializable
private data class TrackersPage(
    val connections: List<ConnectionEdit>,
)

@Serializable
private data class TrackersResult(
    val connections: List<TrackerConnectionView>,
)

@Serializable
private data class KeyEdit(
    val id: String,
    val scopes: List<String>,
    val opds: OpdsOptionsView? = null,
)

@Serializable
private data class ApiKeysPage(
    val hideNsfwOpds: Boolean,
    val keys: List<KeyEdit>,
)

@Serializable
private data class ApiKeysResult(
    val hideNsfwOpds: Boolean,
    val keys: List<ReadingApiKeyView>,
)
