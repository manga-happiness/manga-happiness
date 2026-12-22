package app.mangahappiness.application.models

/** Disk space taken by stored library covers, stored chapter thumbnails and final chapter outputs, in bytes. */
data class StorageUsage(
    val coversBytes: Long,
    val chaptersBytes: Long,
    val thumbnailsBytes: Long = 0,
) {
    val totalBytes: Long get() = coversBytes + thumbnailsBytes + chaptersBytes
}
