package app.mangahappiness.domain.models.webhook

/** The events a webhook may subscribe to, by their public [wire] name. */
enum class WebhookEvent(
    val wire: String,
) {
    CHAPTERS_DISCOVERED("chapters.discovered"),
    DOWNLOAD_STARTED("download.started"),
    DOWNLOAD_FINISHED("download.finished"),
    DOWNLOAD_COMPLETED_IN_MY_LIBRARY("download.completed_in_my_library"),
    NEW_CHAPTER_DOWNLOADED("new_chapter.downloaded"),
    INTERVENTION_REQUIRED("intervention.required"),
    ;

    companion object {
        fun fromWire(value: String): WebhookEvent =
            entries.firstOrNull { it.wire == value } ?: throw WebhookRuleViolation(WebhookRuleViolation.INVALID_EVENT)
    }
}
