package app.mangahappiness.application.models

data class StoredPage(
    val fileName: String,
    val contentType: String,
    val bytes: Long,
    val checksum: String,
)
