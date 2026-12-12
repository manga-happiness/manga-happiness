package app.mangahappiness.server.payloads

import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.models.TrackerProviderInfo
import app.mangahappiness.application.models.TrackerTestResult
import app.mangahappiness.application.models.TrackerWork
import app.mangahappiness.domain.models.tracker.TrackerConnection
import app.mangahappiness.domain.models.tracker.TrackerRuleViolation
import app.mangahappiness.server.http.ApiErrors
import app.mangahappiness.server.http.ApiJson
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.InvalidRequest
import app.mangahappiness.server.http.JSON
import app.mangahappiness.server.http.UnsupportedMediaType
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveText
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

/** A connection or client test result; shared by the tracker and tracker client routes. */
@Serializable
internal data class TrackerTestView(
    val result: String,
    val accountName: String?,
) {
    companion object {
        fun of(value: TrackerTestResult) = TrackerTestView(value.result, value.accountName)
    }
}
