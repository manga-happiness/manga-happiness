package app.mangahappiness.application.models

/** A backup work sent to `toLocal`; [key] only pairs the answer with the request. */
data class UpstreamWorkInput(
    val key: String,
    val url: String,
    val title: String? = null,
    val chapters: List<UpstreamChapterInput> = emptyList(),
)
