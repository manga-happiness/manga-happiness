package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.StreamImage

/**
 * How the OPDS page stream maps to reading progress. A requested image becomes the position of its
 * source page and part, so a later online or downloaded reading resumes on the same page; serving the
 * last image completes the chapter. The saved position maps back to the stream by source page and part,
 * with the saved image index only as a fallback.
 */
object OpdsStreamBusinessService {
    /** The position of the image at [index] of [images]. */
    fun position(
        images: List<StreamImage>,
        index: Int,
    ): ReadingPosition {
        val image = images[index]
        return ReadingPosition(image.sourcePage, image.part, index)
    }

    /** True when [index] is the last image of [images]. */
    fun isLast(
        images: List<StreamImage>,
        index: Int,
    ): Boolean = images.isNotEmpty() && index == images.lastIndex

    /** The stream index of [position] in [images], or null when it matches no image. */
    fun index(
        images: List<StreamImage>,
        position: ReadingPosition,
    ): Int? {
        images.indexOf(StreamImage(position.sourcePage, position.part)).takeIf { it >= 0 }?.let { return it }
        images.indexOfFirst { it.sourcePage == position.sourcePage }.takeIf { it >= 0 }?.let { return it }
        return position.imageIndex.takeIf { it in images.indices }
    }
}
