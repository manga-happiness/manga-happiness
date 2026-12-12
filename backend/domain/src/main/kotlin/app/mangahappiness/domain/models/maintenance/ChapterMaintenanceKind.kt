package app.mangahappiness.domain.models.maintenance

/**
 * What a chapter maintenance run changes in the downloaded chapters' outputs: the format of their
 * images or their container. Each kind keeps its own latest finished run.
 */
enum class ChapterMaintenanceKind {
    /** Images converted to JPEG, WebP or PNG ([ChapterMaintenanceTask.ImageFormat]). */
    IMAGE_FORMAT,

    /** Outputs moved between a folder of images and a CBZ ([ChapterMaintenanceTask.Container]). */
    CONTAINER,
}
