package app.mangahappiness.application.models

/**
 * What a container conversion of a downloaded chapter's output did, once the downloaded chapter
 * records the new output: [relativePath] is the new output (the same name with `.cbz` added or
 * removed), [previousBytes] and [bytes] the output's size before and after, and [files] the number
 * of images written into the new container. [oldOutputRemoved] is false when the old output could
 * not be deleted yet (a file in use): it is never served again and is deleted at the next startup or
 * the next rewrite of the chapter.
 */
data class ContainerConversionResult(
    val relativePath: String,
    val previousBytes: Long,
    val bytes: Long,
    val files: Int,
    val oldOutputRemoved: Boolean,
)
