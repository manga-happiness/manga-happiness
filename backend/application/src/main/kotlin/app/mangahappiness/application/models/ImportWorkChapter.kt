package app.mangahappiness.application.models

/**
 * A chapter of a library work's durable list as the import offers it: displayed [name] and
 * [number] as the source lists them, its canonical number, whether it has a valid download and
 * whether it is a [previousVersion] a repost replaced.
 */
data class ImportWorkChapter(
    val id: String,
    val name: String,
    val number: String?,
    val canonicalNumber: String?,
    val downloaded: Boolean,
    val previousVersion: Boolean = false,
)
