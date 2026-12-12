package app.mangahappiness.application.models

/** Disk space taken by stored library covers and by final chapter outputs, in bytes. */
data class StorageUsage(
    val coversBytes: Long,
    val chaptersBytes: Long,
) {
    val totalBytes: Long get() = coversBytes + chaptersBytes
}
