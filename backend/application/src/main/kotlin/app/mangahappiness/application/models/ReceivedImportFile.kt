package app.mangahappiness.application.models

/** An uploaded file stored in its session, with the size of the upload it replaced, if any. */
data class ReceivedImportFile(
    val path: String,
    val bytes: Long,
    val replacedBytes: Long?,
)
