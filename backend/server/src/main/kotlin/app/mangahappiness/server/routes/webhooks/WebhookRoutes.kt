package app.mangahappiness.server.routes.webhooks

import app.mangahappiness.application.models.RenderedRequest
import app.mangahappiness.application.models.WebhookDraft
import app.mangahappiness.application.models.WebhookOverview
import app.mangahappiness.domain.models.webhook.Webhook
import app.mangahappiness.domain.models.webhook.WebhookDelivery
import app.mangahappiness.domain.models.webhook.WebhookEvent
import app.mangahappiness.domain.models.webhook.WebhookHeader
import app.mangahappiness.domain.models.webhook.WebhookMethod
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import app.mangahappiness.server.payloads.CategoryRuleView
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/** The signed-in user's webhooks, and the read-only overview of every webhook for administrators. Never cached. */
fun Route.webhookRoutes() {
    val webhooks = application.components.webhooks.service

    fun edit(value: Webhook) =
        WebhookEditView(
            value.id,
            value.name,
            value.enabled,
            value.method.name,
            value.url,
            value.headers.map { WebhookHeaderBody(it.name, it.value) },
            value.body,
            value.events.map { it.wire }.sorted(),
            CategoryRuleView.of(webhooks.rule(value.id)),
        )

    get("/api/me/webhooks") {
        val user = call.session().user.id
        call.respondFresh(call.blocking { webhooks.list(user) }.map(::summary))
    }
    post("/api/me/webhooks") {
        val body = call.receiveJson<WebhookBody>()
        val user = call.session().user.id
        call.respondFresh(call.blocking { edit(webhooks.create(user, body.draft())) })
    }
    get("/api/me/webhooks/{id}") {
        val id = call.pathParameter("id")
        val user = call.session().user.id
        call.respondFresh(call.blocking { edit(webhooks.get(user, id)) })
    }
    put("/api/me/webhooks/{id}") {
        val id = call.pathParameter("id")
        val body = call.receiveJson<WebhookBody>()
        val user = call.session().user.id
        call.respondFresh(call.blocking { edit(webhooks.update(user, id, body.draft())) })
    }
    delete("/api/me/webhooks/{id}") {
        val id = call.pathParameter("id")
        val user = call.session().user.id
        call.blocking { webhooks.delete(user, id) }
        call.respondNoContent()
    }
    post("/api/me/webhooks/preview") {
        val body = call.receiveJson<PreviewBody>()
        val user = call.session().user.id
        val rendered = call.blocking { webhooks.preview(user, body.webhook.draft(), WebhookEvent.fromWire(body.event)) }
        call.respondFresh(RenderedRequestView.of(rendered))
    }
    post("/api/me/webhooks/{id}/test") {
        val id = call.pathParameter("id")
        val body = call.receiveJson<TestBody>()
        val user = call.session().user.id
        call.respondFresh(DeliveryView.of(call.blocking { webhooks.test(user, id, WebhookEvent.fromWire(body.event)) }))
    }
    get("/api/me/webhooks/{id}/deliveries") {
        val id = call.pathParameter("id")
        val user = call.session().user.id
        call.respondFresh(call.blocking { webhooks.deliveries(user, id) }.map(DeliveryView::of))
    }
    post("/api/me/webhooks/{id}/deliveries/{deliveryId}/resend") {
        val id = call.pathParameter("id")
        val deliveryId = call.pathParameter("deliveryId")
        val user = call.session().user.id
        call.respondFresh(DeliveryView.of(call.blocking { webhooks.resend(user, id, deliveryId) }))
    }
    get("/api/admin/webhooks") {
        call.respondFresh(call.blocking { webhooks.overview() }.map(::overview))
    }
}

private fun summary(value: Webhook) =
    WebhookSummaryView(
        value.id,
        value.name,
        value.enabled,
        value.method.name,
        value.url,
        value.headers.map { it.name },
        value.body != null,
        value.events.map { it.wire }.sorted(),
    )

private fun overview(value: WebhookOverview) =
    WebhookOverviewView(value.ownerName, summary(value.webhook), value.lastState?.name, value.lastAt)

@Serializable
private data class WebhookHeaderBody(
    val name: String,
    val value: String = "",
)

@Serializable
private data class WebhookBody(
    val name: String,
    val enabled: Boolean = true,
    val method: String,
    val url: String,
    val headers: List<WebhookHeaderBody> = emptyList(),
    val body: String? = null,
    val events: List<String> = emptyList(),
    val rule: CategoryRuleView = CategoryRuleView(),
) {
    fun draft() =
        WebhookDraft(
            name,
            enabled,
            WebhookMethod.valueOf(method),
            url,
            headers.map { WebhookHeader(it.name.trim(), it.value) },
            body?.takeIf { it.isNotEmpty() },
            events.mapTo(mutableSetOf(), WebhookEvent::fromWire),
            rule.rule(),
        )
}

/** A webhook as listings show it: header names only, never their values. */
@Serializable
private data class WebhookSummaryView(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val method: String,
    val url: String,
    val headerNames: List<String>,
    val hasBody: Boolean,
    val events: List<String>,
)

/** A webhook in its owner's editor, header values included. */
@Serializable
private data class WebhookEditView(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val method: String,
    val url: String,
    val headers: List<WebhookHeaderBody>,
    val body: String?,
    val events: List<String>,
    val rule: CategoryRuleView,
)

@Serializable
private data class RenderedRequestView(
    val method: String,
    val url: String,
    val headers: List<WebhookHeaderBody>,
    val body: String?,
) {
    companion object {
        fun of(value: RenderedRequest) =
            RenderedRequestView(value.method, value.url, value.headers.map { WebhookHeaderBody(it.first, it.second) }, value.body)
    }
}

@Serializable
private data class PreviewBody(
    val webhook: WebhookBody,
    val event: String,
)

@Serializable
private data class TestBody(
    val event: String,
)

@Serializable
private data class DeliveryView(
    val id: String,
    val event: String,
    val test: Boolean,
    val state: String,
    val attempts: Int,
    val httpStatus: Int?,
    val errorCode: String?,
    val createdAt: Long,
    val updatedAt: Long,
) {
    companion object {
        fun of(value: WebhookDelivery) =
            DeliveryView(
                value.id,
                value.kind,
                value.test,
                value.state.name,
                value.attempts,
                value.httpStatus,
                value.errorCode,
                value.createdAt,
                value.updatedAt,
            )
    }
}

@Serializable
private data class WebhookOverviewView(
    val owner: String,
    val webhook: WebhookSummaryView,
    val lastState: String?,
    val lastAt: Long?,
)
