package app.mangahappiness.server.routes.account

import app.mangahappiness.domain.models.apikey.CbzMediaType
import app.mangahappiness.domain.models.apikey.OpdsAutomation
import app.mangahappiness.domain.models.apikey.OpdsKeyOptions
import app.mangahappiness.domain.models.apikey.ReadingApiKey
import app.mangahappiness.domain.models.apikey.ReadingApiKeyScope
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import app.mangahappiness.server.payloads.OpdsOptionsView
import app.mangahappiness.server.payloads.ReadingApiKeyView
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/**
 * The signed-in user's own reading API keys. Every operation requires the session (a reading key
 * never manages keys) and only ever sees the caller's keys; another user's key is not found.
 */
fun Route.readingApiKeyRoutes() {
    val keys = application.components.accounts.readingApiKeys
    val trackers = application.components.trackers.service

    get("/api/me/reading-api-keys") {
        val user = call.session().user.id
        call.respondFresh(call.blocking { keys.list(user) }.map(ReadingApiKeyView::of))
    }

    post("/api/me/reading-api-keys") {
        val body = call.receiveJson<ReadingApiKeyRequest>()
        val user = call.session().user
        val issued = call.blocking { keys.create(user.id, body.name, body.scopes, user.role, body.opds?.options() ?: OpdsKeyOptions()) }
        call.respondJson(
            CreatedReadingApiKeyView(ReadingApiKeyView.of(issued.key), issued.secret),
            HttpStatusCode.Created,
            CacheControls.NO_STORE,
        )
    }

    patch("/api/me/reading-api-keys/{keyId}") {
        val keyId = call.pathParameter("keyId")
        val user = call.session().user.id
        val body = call.receiveJson<ReadingApiKeyScopeRequest>()
        val key = call.blocking { keys.setScope(user, keyId, body.scope, body.enabled) }
        call.respondFresh(ReadingApiKeyView.of(key))
    }
    // Replaces the OPDS options; automations the caller cannot see now are kept as stored.
    put("/api/me/reading-api-keys/{keyId}/opds") {
        val keyId = call.pathParameter("keyId")
        val user = call.session().user
        val body = call.receiveJson<OpdsOptionsView>()
        val key = call.blocking { keys.saveOpds(user.id, user.role, keyId, body.options()) }
        call.respondFresh(ReadingApiKeyView.of(key))
    }

    // The OPDS automations the caller may choose, with the tracker connections they name.
    get("/api/me/reading-api-keys/opds-choices") {
        val user = call.session().user
        val view =
            call.blocking {
                val connections = trackers.connections(user.id).associateBy { it.id }
                val names = trackers.providers().associate { it.id to it.name }
                OpdsChoicesView(
                    keys.automationChoices(user.id, user.role).map { choice ->
                        val connection = (choice as? OpdsAutomation.Tracker)?.let { connections[it.connectionId] }
                        val provider = connection?.provider
                        OpdsAutomationChoiceView(choice.wire, kind(choice), provider?.let { names[it] ?: it }, connection?.accountName)
                    },
                )
            }
        call.respondFresh(view)
    }

    // Deletes the key so it stops authorizing on the next request.
    delete("/api/me/reading-api-keys/{keyId}") {
        val keyId = call.pathParameter("keyId")
        val user = call.session().user.id
        call.blocking { keys.revoke(user, keyId) }
        call.respondNoContent(CacheControls.NO_STORE)
    }
}

private fun kind(choice: OpdsAutomation): String =
    when (choice) {
        OpdsAutomation.Readahead -> "readahead"
        OpdsAutomation.Removal -> "removal"
        is OpdsAutomation.Tracker -> "tracker"
    }

@Serializable
private data class ReadingApiKeyRequest(
    val name: String,
    val scopes: List<String> = listOf(ReadingApiKeyScope.READING.wire),
    val opds: OpdsOptionsView? = null,
)

@Serializable
private data class OpdsChoicesView(
    val automations: List<OpdsAutomationChoiceView>,
)

/** One automation the caller may choose; a tracker item names its provider (display name) and account. */
@Serializable
private data class OpdsAutomationChoiceView(
    val id: String,
    val kind: String,
    val provider: String? = null,
    val accountName: String? = null,
)

@Serializable
private data class ReadingApiKeyScopeRequest(
    val scope: String,
    val enabled: Boolean,
)

/** A key just created with its [secret], returned only by the creation response. */
@Serializable
private data class CreatedReadingApiKeyView(
    val key: ReadingApiKeyView,
    val secret: String,
) {
    override fun toString(): String = "CreatedReadingApiKeyView(${key.id}, redacted)"
}
