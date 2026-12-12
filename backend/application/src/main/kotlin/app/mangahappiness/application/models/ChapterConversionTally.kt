package app.mangahappiness.application.models

/**
 * The counts of one chapter's image conversion, for its single log line: images written in the
 * target format ([converted]), written as JPEG instead, by size or by a fallback ([asJpeg]), and
 * [kept] as they were, with the bytes of those images before ([bytesBefore]) and after
 * ([bytesAfter]); a kept image counts the same bytes on both sides. It belongs to one chapter on one
 * thread and is not synchronized.
 */
class ChapterConversionTally {
    var converted: Int = 0
        private set
    var asJpeg: Int = 0
        private set
    var kept: Int = 0
        private set
    var bytesBefore: Long = 0
        private set
    var bytesAfter: Long = 0
        private set

    /** Whether any image was written again: without it the chapter gets no log line. */
    val changed: Boolean get() = converted + asJpeg > 0

    /** An image of [bytes] kept as it was. */
    fun kept(bytes: Long) {
        kept++
        bytesBefore += bytes
        bytesAfter += bytes
    }

    /** An image of [before] bytes written in the target format, now [after] bytes. */
    fun converted(
        before: Long,
        after: Long,
    ) {
        converted++
        bytesBefore += before
        bytesAfter += after
    }

    /** An image of [before] bytes written as JPEG instead of the target format, now [after] bytes. */
    fun asJpeg(
        before: Long,
        after: Long,
    ) {
        asJpeg++
        bytesBefore += before
        bytesAfter += after
    }

    /**
     * An image of [before] bytes split into [converted] parts written in the target format and [asJpeg]
     * parts written as JPEG instead, of [after] bytes together: each part counts as one image, and the
     * image's bytes count once.
     */
    fun parts(
        before: Long,
        converted: Int,
        asJpeg: Int,
        after: Long,
    ) {
        require(converted >= 0 && asJpeg >= 0 && converted + asJpeg > 0)
        this.converted += converted
        this.asJpeg += asJpeg
        bytesBefore += before
        bytesAfter += after
    }

    /** An image of [before] bytes written for [reason], now [after] bytes. */
    fun written(
        reason: ImageWriteReason,
        before: Long,
        after: Long,
    ) = when (reason) {
        ImageWriteReason.TARGET -> converted(before, after)
        ImageWriteReason.JPEG_BY_SIZE -> asJpeg(before, after)
    }
}
