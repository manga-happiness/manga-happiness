package app.mangahappiness.application

/** A webhook request that got no HTTP answer; [code] is `WEBHOOK_TIMEOUT`, `WEBHOOK_CONNECTION_FAILED` or `WEBHOOK_REDIRECT`. */
class WebhookSendFailure(
    val code: String,
) : RuntimeException("Webhook delivery: $code") {
    companion object {
        const val TIMEOUT = "WEBHOOK_TIMEOUT"
        const val CONNECTION_FAILED = "WEBHOOK_CONNECTION_FAILED"
        const val HTTP_STATUS = "WEBHOOK_HTTP_STATUS"
    }
}
