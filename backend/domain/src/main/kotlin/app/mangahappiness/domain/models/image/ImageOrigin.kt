package app.mangahappiness.domain.models.image

/** Where a served image comes from: a downloaded chapter of the platform, or a source read online. */
enum class ImageOrigin {
    DOWNLOADED,
    ONLINE,
}
