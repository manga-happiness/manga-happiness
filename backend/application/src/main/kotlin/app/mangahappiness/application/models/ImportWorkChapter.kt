package app.mangahappiness.application.models

/**
 * A chapter of a library work's durable list as the import offers it: displayed [name] and
 * [number] as the source lists them, its canonical number, whether it has a valid download,
 * whether it is a [previousVersion] a repost replaced and whether it is a [local] chapter an
 * earlier import created.
 */
data class ImportWorkChapter(
    val id: String,
    val name: String,
    val number: String?,
    val canonicalNumber: String?,
    val downloaded: Boolean,
    val previousVersion: Boolean = false,
    val local: Boolean = false,
)
