package app.mangahappiness.infrastructure.storage

/** How a library cover file is named: the work's library id and the extension of its content type. */
internal object CoverFileNames {
    private val extensions =
        mapOf(
            "image/jpeg" to "jpg",
            "image/png" to "png",
            "image/webp" to "webp",
            "image/gif" to "gif",
            "image/avif" to "avif",
        )
    private val libraryId = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
    private val cover = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}\\.(jpg|png|webp|gif|avif|bin)")

    fun safe(id: String): Boolean = libraryId.matches(id)

    fun extension(contentType: String): String? = extensions[contentType]

    fun isCover(name: String): Boolean = cover.matches(name)

    /** The file name of the cover of [id]; null for an id or a type no cover is stored with. */
    fun of(
        id: String,
        contentType: String,
    ): String? = extension(contentType)?.takeIf { safe(id) }?.let { "$id.$it" }
}
