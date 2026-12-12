package app.mangahappiness.server.routes.library

import app.mangahappiness.domain.models.library.WorkNsfw
import app.mangahappiness.server.http.InvalidRequest
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.payloads.WorkNsfwSettingsBody
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/**
 * The NSFW classification of server library works: curators edit one work; administrators choose
 * whether admissions copy the source's value and can classify every current work as No. Every
 * change advances the library revision, so open lists and pages reload.
 */
fun Route.workClassificationRoutes() {
    val classification = application.components.library.classification
    val changes = application.components.library.changes

    // Under `/api/library/`, so a success advances the library revision by itself.
    put("/api/library/entries/{id}/nsfw") {
        val id = call.pathParameter("id")
        val body = call.receiveJson<WorkNsfwBody>()
        val nsfw = call.blocking { classification.classify(id, classificationOf(body.expected), classificationOf(body.value)) }
        call.respondFresh(WorkNsfwView(body.value, nsfw))
    }
    get("/api/settings/work-nsfw") {
        call.respondFresh(WorkNsfwSettingsBody(call.blocking { classification.propagateSourceNsfw() }))
    }
    put("/api/settings/work-nsfw") {
        val body = call.receiveJson<WorkNsfwSettingsBody>()
        call.respondFresh(WorkNsfwSettingsBody(call.blocking { classification.savePropagateSourceNsfw(body.propagateSourceNsfw) }))
    }
    post("/api/settings/work-nsfw/disable-all") {
        val changed = call.blocking { classification.disableAll() }
        changes.changed()
        call.respondFresh(DisabledWorksBody(changed))
    }
}

private fun classificationOf(value: String): WorkNsfw = WorkNsfw.entries.firstOrNull { it.name == value } ?: throw InvalidRequest()

/** `YES`, `NO` or `INHERIT`; [expected] is the classification the editor saw, so a concurrent change is refused. */
@Serializable
private data class WorkNsfwBody(
    val value: String,
    val expected: String,
)

/** The saved classification and whether the work is NSFW with it. */
@Serializable
private data class WorkNsfwView(
    val value: String,
    val nsfw: Boolean,
)

@Serializable
private data class DisabledWorksBody(
    val changed: Int,
)
