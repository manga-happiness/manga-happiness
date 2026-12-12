package app.mangahappiness.domain.models.library

/** Whether discovered chapters are downloaded and whether chapters with a downloaded number are skipped. */
data class AutomaticDownloadSettings(
    val downloadNew: Boolean = true,
    val skipDuplicates: Boolean = true,
)
