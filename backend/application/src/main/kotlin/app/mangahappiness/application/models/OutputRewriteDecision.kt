package app.mangahappiness.application.models

import app.mangahappiness.domain.models.image.ImageFormat
import java.nio.file.Path

/** What an output rewrite does with one image: keep it as it is, or replace it. */
sealed interface OutputRewriteDecision {
    /** The image stays byte for byte, with its name and manifest item. */
    data object Keep : OutputRewriteDecision

    /**
     * The image becomes [file], a regular file written directly in the transformation's scratch
     * folder whose header announces [format]. Its name keeps the `NNNNNN__NNNNNN` prefix and takes
     * [format]'s extension; its manifest item gets the new name, size and checksum.
     */
    data class Replace(
        val file: Path,
        val format: ImageFormat,
    ) : OutputRewriteDecision
}
