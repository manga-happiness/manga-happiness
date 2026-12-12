package app.mangahappiness.infrastructure.storage

/** One item of a manifest's `files`: the image [name] of source [page], cut [part], with its size and SHA-256. */
internal data class ManifestFile(
    val page: Int,
    val part: Int,
    val name: String,
    val bytes: Long,
    val checksum: String,
)
