package app.mangahappiness.application.models

/** Why an image was written in the format it got. */
enum class ImageWriteReason {
    /** Written in the target's format and quality. */
    TARGET,

    /** Written as JPEG at the target's quality because the target's format cannot hold its size. */
    JPEG_BY_SIZE,
}
