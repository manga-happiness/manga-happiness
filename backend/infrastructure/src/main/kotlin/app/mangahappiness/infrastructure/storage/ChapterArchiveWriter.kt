package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The one writer of chapter CBZ archives: the promotion of a download ([LocalChapterProcessor]) and
 * every rewrite of an existing CBZ ([ChapterOutputRewriter]) build their archive through it.
 *
 * Invariants:
 * - The archive is a new file (`CREATE_NEW`): a ZIP at level 0 (the reader reads entries without
 *   inflating them), every entry with `time = 0`, so the same entries always give the same bytes.
 * - Entries are written in the order of [ComicInfoEntry.expectedNames], the order the validation
 *   of an output requires: the images in manifest order, the declared `ComicInfo.xml`, then
 *   `manifest.json` last. An entry out of that order, or an archive that does not end with the
 *   manifest, is refused with `INVALID_OUTPUT_ORDER` (the caller discards the file).
 * - Content is copied in bounded buffers, checking the cancellation before each entry and between
 *   buffers; [archiveEntry] sees each entry name before it is written (tests).
 * - The archive is forced to disk once complete. Validating it and moving it into place are the
 *   caller's.
 */
internal class ChapterArchiveWriter(
    private val files: ChapterOutputFiles,
    private val archiveEntry: (String) -> Unit = {},
) {
    /**
     * Writes the archive [target] with the entries [entries] adds in order; [metadata] is the
     * `ComicInfo.xml` the manifest declares, or null when it declares none.
     */
    fun write(
        target: Path,
        metadata: ComicInfoEntry?,
        cancelled: () -> Boolean,
        entries: Entries.() -> Unit,
    ) {
        val names = ArrayList<String>()
        ZipOutputStream(Files.newOutputStream(target, CREATE_NEW, WRITE).buffered(BUFFER)).use { zip ->
            zip.setLevel(0)
            Entries(zip, metadata, names, cancelled).entries()
        }
        if (names != ComicInfoEntry.expectedNames(names.filter { it.matches(ChapterOutputFiles.FILE_NAME) }, metadata)) {
            throw FileFailure("INVALID_OUTPUT_ORDER")
        }
        FileChannel.open(target, WRITE).use { it.force(true) }
    }

    /**
     * Streams an archive for delivery to [output], which stays open: the entries [entries] adds in
     * order, images then the `ComicInfo.xml` [metadata] declares, and never the platform manifest.
     */
    fun stream(
        output: OutputStream,
        metadata: ComicInfoEntry?,
        cancelled: () -> Boolean,
        entries: Entries.() -> Unit,
    ) {
        val names = ArrayList<String>()
        val kept =
            object : FilterOutputStream(output) {
                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ) = out.write(b, off, len)

                override fun close() = flush()
            }
        ZipOutputStream(kept.buffered(BUFFER)).use { zip ->
            zip.setLevel(0)
            Entries(zip, metadata, names, cancelled).entries()
            val expected = ComicInfoEntry.expectedNames(names.filter { it.matches(ChapterOutputFiles.FILE_NAME) }, metadata)
            if (names != expected.filter { it != ChapterOutputFiles.MANIFEST }) throw FileFailure("INVALID_OUTPUT_ORDER")
        }
    }

    /** The entries of one archive being written, added in order. */
    inner class Entries internal constructor(
        private val zip: ZipOutputStream,
        private val metadata: ComicInfoEntry?,
        private val names: MutableList<String>,
        private val cancelled: () -> Boolean,
    ) {
        /** Adds entry [name] with the content [open] returns, copied in bounded buffers and closed. */
        fun copy(
            name: String,
            open: () -> InputStream,
        ) = entry(name) { open().use { files.copy(it, zip, cancelled) } }

        /** Adds entry [name] with [bytes], written at once. */
        fun write(
            name: String,
            bytes: ByteArray,
        ) = entry(name) { zip.write(bytes) }

        private fun entry(
            name: String,
            content: () -> Unit,
        ) {
            if (!admits(name)) throw FileFailure("INVALID_OUTPUT_ORDER")
            files.checkCancellation(cancelled)
            archiveEntry(name)
            zip.putNextEntry(ZipEntry(name).also { it.time = 0 })
            names += name
            content()
            zip.closeEntry()
        }

        /** Whether [name] may follow the entries written so far, in the order of [ComicInfoEntry.expectedNames]. */
        private fun admits(name: String): Boolean {
            val last = names.lastOrNull()
            return when {
                last == ChapterOutputFiles.MANIFEST -> false
                name == ChapterOutputFiles.MANIFEST -> last != null && (metadata == null || last == ComicInfoWriter.NAME)
                name == ComicInfoWriter.NAME -> metadata != null && last != null && last != ComicInfoWriter.NAME
                else -> name.matches(ChapterOutputFiles.FILE_NAME) && last != ComicInfoWriter.NAME
            }
        }
    }

    private companion object {
        const val BUFFER = 64 * 1024
    }
}
