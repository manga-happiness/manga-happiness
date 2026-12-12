package app.mangahappiness.application.models

/** A backup chapter sent to `toLocal`: its upstream URL and what the backup knows about it. */
data class UpstreamChapterInput(
    val url: String,
    val name: String? = null,
    val number: String? = null,
    val scanlator: String? = null,
)
