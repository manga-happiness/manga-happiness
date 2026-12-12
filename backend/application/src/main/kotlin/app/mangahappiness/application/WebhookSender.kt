package app.mangahappiness.application

import app.mangahappiness.application.models.RenderedRequest

/** Sends one rendered webhook request and returns its HTTP status; failures are [WebhookSendFailure]. */
interface WebhookSender {
    fun send(request: RenderedRequest): Int
}
