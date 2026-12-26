package app.mangahappiness.application.models

/** Whether a solver may deliver the pages of a source, and whether the active runner can do it (null while it is stopped). */
data class SourcePageDeliveryView(
    val allowed: Boolean,
    val supported: Boolean?,
)
