package app.mangahappiness.domain.models.library

/** The automation uses that keep their own category rule; each webhook keeps one too. */
enum class CategoryUse(
    val key: String,
) {
    CHECK("check"),
    DOWNLOAD("download"),
    REMOVAL("removal"),
    READAHEAD("readahead"),
    ;

    companion object {
        fun webhook(webhookId: String): String = "webhook:$webhookId"
    }
}
