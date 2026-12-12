package app.mangahappiness.application.services

import app.mangahappiness.application.models.ChapterConversionOrigin
import app.mangahappiness.application.models.ChapterConversionTally
import app.mangahappiness.domain.models.image.ImageFormat

/**
 * The text of the single log line of a chapter's image conversion, the same for the maintenance
 * conversion and for chapters converted while they are saved: one `INFO` per chapter with an image
 * written again ([converted]) and one `WARN` per chapter whose conversion failed ([failed]). The
 * lines carry the downloaded chapter id, titles, counts, sizes and codes only, never paths.
 */
object ChapterConversionLog {
    /**
     * The `INFO` line of downloaded chapter [downloadId] (of [work], [chapter]) converted to [target]
     * from [origin], or null when [tally] changed nothing (no line then):
     * `Image conversion (<origin>): download <id> (work "…", chapter "…") to WEBP: <n> images converted, <m> as JPEG, <k> kept, <a> -> <b> bytes`.
     */
    fun converted(
        origin: ChapterConversionOrigin,
        downloadId: String,
        work: String?,
        chapter: String?,
        target: ImageFormat,
        tally: ChapterConversionTally,
    ): String? {
        if (!tally.changed) return null
        return "${prefix(origin, downloadId, work, chapter)} to ${target.name}: ${tally.converted} images converted, " +
            "${tally.asJpeg} as JPEG, ${tally.kept} kept, ${tally.bytesBefore} -> ${tally.bytesAfter} bytes"
    }

    /**
     * The `WARN` line of downloaded chapter [downloadId] (of [work], [chapter], when known) whose
     * conversion to [target] from [origin] failed with [code]: the chapter kept its original output
     * (maintenance) or was saved unconverted (save).
     */
    fun failed(
        origin: ChapterConversionOrigin,
        downloadId: String,
        work: String?,
        chapter: String?,
        target: ImageFormat,
        code: String,
    ): String = "${prefix(origin, downloadId, work, chapter)} to ${target.name} failed and ${origin.failure}, code $code"

    private fun prefix(
        origin: ChapterConversionOrigin,
        downloadId: String,
        work: String?,
        chapter: String?,
    ): String {
        val described = if (work != null && chapter != null) " (work \"$work\", chapter \"$chapter\")" else ""
        return "Image conversion (${origin.label}): download $downloadId$described"
    }
}
