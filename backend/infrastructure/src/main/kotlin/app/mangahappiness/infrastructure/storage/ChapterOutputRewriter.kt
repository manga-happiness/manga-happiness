package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.ContainerConversionResult
import app.mangahappiness.application.models.OutputRewriteDecision
import app.mangahappiness.application.models.OutputRewriteEntry
import app.mangahappiness.application.models.OutputRewriteResult
import app.mangahappiness.application.ports.ChapterOutputRewrite
import app.mangahappiness.application.ports.DownloadedChapterGuard
import app.mangahappiness.application.ports.OutputEntryTransformation
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * The one way to rewrite the existing output of a downloaded chapter ([ChapterOutputRewrite]): the
 * image conversion replaces images through it, and the container conversion moves the output between
 * a folder and a CBZ. The image conversion keeps the output's path and format; the container
 * conversion changes only the container (the path's `.cbz` and `options.saveAsCbz`).
 *
 * Invariants:
 * - Everything is built in the private work folder `staging/.processing/rewrite-<id>/` of the download root
 *   (same volume as `library/`): `new/` or `new.cbz`, one extracted image at a time in `input/`, the
 *   transformation's `scratch/`. The served output is only read until the swap.
 * - A new CBZ is written by [ChapterArchiveWriter], the writer of promotion; the images of a new
 *   folder and its `ComicInfo.xml` are copied one entry at a time into new files ([copyEntry]).
 * - The new output is validated with [ChapterOutputFiles.validate], the validation of promotion,
 *   before the swap. The swap runs while holding the chapter's [DownloadedChapterGuard], after
 *   re-reading the downloaded chapter (same id, path and format, or `CHAPTER_CHANGED`) and checking
 *   that the output still holds the exact manifest bytes validated at the start (another rewrite or
 *   a deletion in between is `CHAPTER_CHANGED`). The guard is never held while images are copied or
 *   transformed.
 * - A CBZ is swapped by one `ATOMIC_MOVE` + `REPLACE_EXISTING`. A folder is swapped by writing the
 *   durable marker `swap.json`, moving the output to `old/` and `new/` into its place (both atomic
 *   renames on the volume), then deleting `old/` and the marker. A manifest-only rewrite of a folder
 *   replaces `manifest.json` alone by one atomic move.
 * - A container conversion builds the same files, bytes and order in the other container, with only
 *   `options.saveAsCbz` changed in the manifest, and validates them in that container. Under the guard
 *   it refuses with `TARGET_OCCUPIED`, deleting nothing, when anything (a file, a folder, a link) is
 *   at the other container's place; otherwise it writes the durable marker `container.json` (`from`,
 *   `to`, target `format`), moves the new output to `to` by one atomic rename and calls the caller's
 *   commit, the conditional update of the downloaded chapter and the point where the chapter
 *   switches. A refused or failed commit takes the new output back. After the commit the original
 *   (no longer served) is deleted, then the work folder; when that deletion fails the marker stays
 *   for [settle], and the conversion still succeeds.
 * - Any failure or cancellation before the swap (or the container's move) leaves the original
 *   untouched and deletes the work folder. Once the original left its place, or once a container
 *   marker exists, the work folder is never deleted until the outputs agree with the downloaded
 *   chapter: a failed second rename puts the original back, and if even that fails the marker stays
 *   for [settle] (at the next rewrite of the chapter or at startup).
 * - The rewriter deletes an output only where an output of the chapter belongs, when its manifest
 *   names the chapter, never through a link and never at the path the downloaded chapter records.
 * - Only one rewrite of a chapter runs at a time in the process; another one (of any kind) is
 *   refused with `REWRITE_IN_PROGRESS`, so two rewrites never share (or delete) the same work folder.
 * - [recover] runs at startup before outputs are reconciled or served and settles every
 *   `rewrite-*` work folder left by a stop, also where earlier versions kept them (see [settle]).
 */
class ChapterOutputRewriter internal constructor(
    path: Path,
    private val guard: DownloadedChapterGuard,
    /** The current downloaded chapter of an id, re-read right before every swap. */
    private val records: (String) -> DownloadedChapter?,
    /** Sees each file written into a new archive or folder, and the manifest of a manifest-only folder rewrite (tests). */
    private val archiveEntry: (String) -> Unit,
    /** Sees each [RewriteStep] of the swap (tests). */
    private val reached: (RewriteStep) -> Unit,
) : ChapterOutputRewrite {
    constructor(
        path: Path,
        guard: DownloadedChapterGuard,
        records: (String) -> DownloadedChapter?,
    ) : this(path, guard, records, {}, {})

    private val files = ChapterOutputFiles(path)
    private val root: Path = files.root
    private val archives = ChapterArchiveWriter(files, archiveEntry)

    /** Whether the original output of a folder swap is out of its place, so the work folder holds it. */
    private class SwapState {
        var stranded = false
    }

    /** Whether the work folder of a container conversion holds a marker that must survive for [settle]. */
    private class ContainerState {
        var marked = false
    }

    /**
     * A container conversion a `container.json` marker describes: from the output [from] (at
     * [fromRelative]) to the output [to] (at [toRelative]) in the container [cbz].
     */
    private class ContainerMove(
        val fromRelative: String,
        val from: Path,
        val toRelative: String,
        val to: Path,
        val cbz: Boolean,
    )

    /** A new output built in the work folder, with the number of replaced images. */
    private class Built(
        val path: Path,
        val replaced: Int,
    )

    /** What one image becomes: its [name], manifest [item] and [content] file, and whether it was replaced. */
    private class Decided(
        val name: String,
        val item: JsonElement,
        val content: Path,
        val replaced: Boolean,
    )

    private enum class Outcome { NONE, DISCARDED, COMPLETED, UNDONE, KEPT }

    private class Settlement(
        val outcome: Outcome,
        val code: String? = null,
    )

    override fun rewrite(
        chapter: DownloadedChapter,
        transformation: OutputEntryTransformation,
        cancelled: () -> Boolean,
    ): OutputRewriteResult =
        exclusively(chapter.id) {
            rewrite(chapter, ExpectedOutput(chapter.id, ManifestIdentity.of(chapter), chapter.cbz), null, transformation, cancelled)
        }

    override fun retitle(
        chapter: DownloadedChapter,
        series: String,
        cancelled: () -> Boolean,
    ): OutputRewriteResult =
        exclusively(chapter.id) {
            val expected = ExpectedOutput(chapter.id, ManifestIdentity.of(chapter), chapter.cbz)
            rewrite(chapter, expected, null, KEEP_IMAGES, cancelled) { ComicInfoWriter.withSeries(it, series) }
        }

    override fun convertContainer(
        chapter: DownloadedChapter,
        target: OutputFormat,
        progress: (done: Int, total: Int) -> Unit,
        cancelled: () -> Boolean,
        commit: (relativePath: String, bytes: Long) -> Boolean,
    ): ContainerConversionResult {
        require(chapter.format != target) { "The output of downloaded chapter ${chapter.id} is already $target" }
        return exclusively(chapter.id) { container(chapter, target == OutputFormat.CBZ, progress, cancelled, commit) }
    }

    /**
     * Settles every `rewrite-<id>` work folder left by a stop (an interrupted swap or container conversion),
     * also in the place of earlier versions, which is then removed, holding each chapter's guard (see [settle]). Runs at startup, before the
     * reconciliation of outputs and before any request is served. A folder that cannot be settled
     * safely is kept untouched and reported.
     */
    fun recover(): OutputRewriteRecovery {
        var completed = 0
        var undone = 0
        var discarded = 0
        val kept = linkedMapOf<String, String>()
        for (child in children(ChapterOutputFiles.PROCESSING) + children(ChapterOutputFiles.PREVIOUS_PROCESSING)) {
            val name = child.fileName.toString()
            val id = name.removePrefix(WORK_PREFIX).takeIf { name.startsWith(WORK_PREFIX) && it.matches(ChapterOutputFiles.ID) } ?: continue
            val settlement =
                try {
                    exclusively(id) { guard.locked(id) { settle(id, child) } }
                } catch (failure: Exception) {
                    Settlement(Outcome.KEPT, (failure as? FileFailure)?.code ?: failure.javaClass.simpleName)
                }
            when (settlement.outcome) {
                Outcome.NONE -> {}

                Outcome.DISCARDED -> {
                    discarded++
                }

                Outcome.COMPLETED -> {
                    completed++
                }

                Outcome.UNDONE -> {
                    undone++
                }

                Outcome.KEPT -> {
                    kept[id] = settlement.code ?: UNRESOLVED
                }
            }
        }
        removePreviousPlace()
        return OutputRewriteRecovery(completed, undone, discarded, kept)
    }

    /** What [place] holds, or nothing when it is a link or junction, which is never entered. */
    private fun children(place: String): List<Path> {
        val folder = root.resolve(place)
        if (Files.isSymbolicLink(folder) || !Files.isDirectory(folder, NOFOLLOW_LINKS) || folder.toRealPath() != folder) return emptyList()
        return Files.newDirectoryStream(folder).use { it.toList() }.sortedBy { it.fileName.toString() }
    }

    /**
     * Removes the work place of earlier versions with the unfinished outputs of downloads in it, which are built again
     * from their pages. A rewrite kept for inspection stays, and so does anything else.
     */
    private fun removePreviousPlace() {
        for (child in children(ChapterOutputFiles.PREVIOUS_PROCESSING)) {
            val name = child.fileName.toString()
            if (name.matches(ChapterOutputFiles.ID) && !name.startsWith(WORK_PREFIX)) runCatching { OwnedDownloadTree(root).delete(child) }
        }
        // The mounted folder may not be ours to change: an empty folder left in it does no harm.
        if (children(ChapterOutputFiles.PREVIOUS_PROCESSING).isEmpty()) {
            runCatching { Files.deleteIfExists(root.resolve(ChapterOutputFiles.PREVIOUS_PROCESSING)) }
        }
    }

    /**
     * Runs [action] as the only rewrite of [id]'s work folder in this process: a second rewrite (or
     * recovery) of the same chapter while one runs is refused with `REWRITE_IN_PROGRESS` instead of
     * sharing, settling or deleting the work folder (and the original it may hold) under the first.
     */
    private fun <T> exclusively(
        id: String,
        action: () -> T,
    ): T {
        if (!id.matches(ChapterOutputFiles.ID)) throw FileFailure("INVALID_STORAGE_ID")
        val work = work(id)
        if (!active.add(work)) throw FileFailure(ChapterOutputRewrite.REWRITE_IN_PROGRESS)
        try {
            return action()
        } finally {
            active.remove(work)
        }
    }

    /**
     * The rewrite itself; the caller runs it [exclusively]. With [comicInfo], the output's
     * `ComicInfo.xml` becomes what it answers and the manifest declares it; an output without one, or
     * one [comicInfo] leaves as it is (null), is not rewritten.
     */
    private fun rewrite(
        chapter: DownloadedChapter,
        expected: ExpectedOutput,
        manifestEdit: ((JsonObject) -> JsonObject)?,
        transformation: OutputEntryTransformation?,
        cancelled: () -> Boolean,
        comicInfo: ((ByteArray) -> ByteArray?)? = null,
    ): OutputRewriteResult {
        val destination = files.output(chapter.relativePath, chapter.id, chapter.cbz)
        val work = work(chapter.id)
        settleBefore(chapter.id)
        if (!Files.exists(destination, NOFOLLOW_LINKS)) throw FileFailure("MISSING_OUTPUT")
        files.checkCancellation(cancelled)
        // 1. The current output agrees with its own manifest; these manifest bytes are what the swap later expects.
        val original = files.validate(destination, expected)
        val previousBytes = files.size(destination)
        val unchanged = OutputRewriteResult(false, 0, previousBytes, previousBytes)
        val metadata = comicInfo?.let { change -> comicInfo(destination, chapter.cbz, original)?.let(change) ?: return unchanged }
        val edit = metadata?.let { bytes -> { manifest: JsonObject -> withMetadata(manifest, bytes) } } ?: manifestEdit
        if (transformation == null && edit == null) return OutputRewriteResult(false, 0, previousBytes, previousBytes)
        val state = SwapState()
        Files.createDirectories(work)
        try {
            if (!chapter.cbz && transformation == null) {
                // A manifest-only rewrite of a folder replaces manifest.json alone, atomically.
                val temporary = work.resolve(ChapterOutputFiles.MANIFEST)
                building(chapter, destination, original, cancelled) {
                    val manifest = manifest(original.manifest, edit, null)
                    write(temporary, manifest)
                    archiveEntry(ChapterOutputFiles.MANIFEST)
                    files.validate(destination, expected, manifest)
                }
                files.checkCancellation(cancelled)
                return swapping(chapter, destination, original, cancelled) {
                    Files.move(temporary, destination.resolve(ChapterOutputFiles.MANIFEST), ATOMIC_MOVE, REPLACE_EXISTING)
                    // The swap is done: a failure to measure it is not a failure of the rewrite.
                    OutputRewriteResult(true, 0, previousBytes, runCatching { files.size(destination) }.getOrDefault(previousBytes))
                }
            }
            val built =
                building(chapter, destination, original, cancelled) {
                    // 2-3. The new output and its manifest, in the work folder.
                    val built =
                        if (chapter.cbz) {
                            buildArchive(destination, work, original, edit, transformation, metadata, cancelled)
                        } else {
                            buildFolder(destination, work, original, edit, checkNotNull(transformation), metadata, cancelled)
                        }
                    // 4. The new output passes the validation of promotion before it may take the original's place.
                    built.takeUnless { it.replaced == 0 && edit == null }?.also { files.validate(it.path, expected) }
                } ?: return OutputRewriteResult(false, 0, previousBytes, previousBytes)
            val bytes = files.size(built.path)
            files.checkCancellation(cancelled)
            // 5. The swap, under the chapter's guard.
            return swapping(chapter, destination, original, cancelled) {
                if (chapter.cbz) {
                    Files.move(built.path, destination, ATOMIC_MOVE, REPLACE_EXISTING)
                } else {
                    swapFolder(chapter, work, built.path, destination, state)
                }
                OutputRewriteResult(true, built.replaced, previousBytes, bytes)
            }
        } finally {
            // Once the original left its place the work folder holds it: only settle() may remove it then.
            if (!state.stranded) runCatching { OwnedDownloadTree(root).delete(work) }
        }
    }

    /**
     * The container conversion of [chapter] to a CBZ when [cbz] or to a folder otherwise (D4); the
     * caller runs it [exclusively]. Steps 1-3 run without the guard; 4-9 hold it ([swapping]).
     */
    private fun container(
        chapter: DownloadedChapter,
        cbz: Boolean,
        progress: (done: Int, total: Int) -> Unit,
        cancelled: () -> Boolean,
        commit: (relativePath: String, bytes: Long) -> Boolean,
    ): ContainerConversionResult {
        val from = files.output(chapter.relativePath, chapter.id, chapter.cbz)
        val toRelative = files.counterpart(chapter.relativePath, chapter.id, chapter.cbz)
        val to = files.output(toRelative, chapter.id, cbz)
        val work = work(chapter.id)
        settleBefore(chapter.id)
        if (!Files.exists(from, NOFOLLOW_LINKS)) throw FileFailure("MISSING_OUTPUT")
        files.checkCancellation(cancelled)
        // 1. The current output agrees with its own manifest; these manifest bytes are what the swap later expects.
        val identity = ManifestIdentity.of(chapter)
        val original = files.validate(from, ExpectedOutput(chapter.id, identity, chapter.cbz))
        val previousBytes = files.size(from)
        // Checked again under the guard; refusing here only spares the copy.
        if (Files.exists(to, NOFOLLOW_LINKS)) throw FileFailure(ChapterOutputRewrite.TARGET_OCCUPIED)
        val state = ContainerState()
        Files.createDirectories(work)
        try {
            val built =
                building(chapter, from, original, cancelled) {
                    // 2. The same files, bytes and order in the other container; the manifest changes only options.saveAsCbz.
                    val manifest = manifest(original.manifest, { ManifestOptions.withSaveAsCbz(it, cbz) }, null)
                    val built =
                        if (cbz) {
                            pack(from, work, original, manifest, progress, cancelled)
                        } else {
                            unpack(from, work, original, manifest, progress, cancelled)
                        }
                    // 3. The new output passes the validation of promotion in its container.
                    files.validate(built, ExpectedOutput(chapter.id, identity, cbz))
                    built
                }
            val bytes = files.size(built)
            files.checkCancellation(cancelled)
            // 4. Under the chapter's guard: the same record and manifest, and nothing where the new output goes.
            return swapping(chapter, from, original, cancelled) {
                if (Files.exists(to, NOFOLLOW_LINKS)) throw FileFailure(ChapterOutputRewrite.TARGET_OCCUPIED)
                // 5. The durable marker: from here an interruption is settled by the record (see settle).
                write(work.resolve(CONTAINER_MARKER), containerMarker(chapter.relativePath, toRelative, cbz))
                state.marked = true
                val committed =
                    try {
                        reached(RewriteStep.CONTAINER_MARKED)
                        // 6. The new output at its place, by one rename on the volume.
                        files.rejectLinks(to.parent)
                        Files.move(built, to, ATOMIC_MOVE)
                        reached(RewriteStep.CONTAINER_MOVED)
                        // 7. The commit point: the downloaded chapter records the new output.
                        commit(toRelative, bytes)
                    } catch (failure: Throwable) {
                        withdraw(chapter.id, to, toRelative, cbz, work, state, failure)
                        throw failure
                    }
                if (!committed) {
                    val failure = FileFailure(ChapterOutputRewrite.CHAPTER_CHANGED)
                    withdraw(chapter.id, to, toRelative, cbz, work, state, failure)
                    throw failure
                }
                reached(RewriteStep.COMMITTED)
                // 8. The original is no longer served; a deletion that fails (a file in use) leaves the marker for settle().
                val removed =
                    try {
                        reached(RewriteStep.ORIGINAL_DELETING)
                        removeNamed(from, chapter.id, chapter.cbz)
                    } catch (_: Exception) {
                        false
                    }
                // 9. With the original gone the marker has nothing left to settle: the work folder goes too.
                if (removed) state.marked = false
                ContainerConversionResult(toRelative, previousBytes, bytes, original.files.size, removed)
            }
        } finally {
            // A marker stays with its work folder until the outputs agree with the record: only settle() may remove it then.
            if (!state.marked) runCatching { OwnedDownloadTree(root).delete(work) }
        }
    }

    /**
     * Takes back the new output moved to [to] by a container conversion whose commit was refused or
     * failed: deletes it when the downloaded chapter [id] does not record it and its manifest names the
     * chapter, then the marker. When the record names [to] after all, or the undo fails (added to
     * [failure]), the marker stays for [settle].
     */
    private fun withdraw(
        id: String,
        to: Path,
        toRelative: String,
        cbz: Boolean,
        work: Path,
        state: ContainerState,
        failure: Throwable,
    ) {
        try {
            if (records(id)?.relativePath == toRelative || !removeNamed(to, id, cbz)) return
            Files.delete(work.resolve(CONTAINER_MARKER))
            state.marked = false
        } catch (undo: Exception) {
            failure.addSuppressed(undo)
        }
    }

    /**
     * Deletes the output at [path] in the container [cbz] when its manifest names downloaded chapter
     * [id], never following a link; a folder's manifest goes last, so a deletion cut short (a file in
     * use) leaves an output that still names its chapter. Returns whether nothing of it is left there:
     * false when what is there is not an output of [id] (a link, the other container, an unreadable or
     * other manifest), which stays untouched. A failure to delete propagates.
     */
    private fun removeNamed(
        path: Path,
        id: String,
        cbz: Boolean,
    ): Boolean {
        val attributes =
            try {
                Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                return true
            }
        if (attributes.isSymbolicLink || attributes.isOther || (if (cbz) !attributes.isRegularFile else !attributes.isDirectory)) {
            return false
        }
        val named =
            try {
                ManifestIdentity.downloadId(files.readManifest(path, cbz)) == id
            } catch (_: FileFailure) {
                false
            } catch (_: ZipException) {
                false
            } catch (_: NoSuchFileException) {
                false
            }
        if (!named) return false
        val tree = OwnedDownloadTree(root)
        if (!cbz) {
            Files
                .newDirectoryStream(path)
                .use { it.toList() }
                .filter { it.fileName.toString() != ChapterOutputFiles.MANIFEST }
                .forEach(tree::delete)
        }
        tree.delete(path)
        return true
    }

    /**
     * Runs [action], which builds or checks the new output without the guard. A failure there is
     * reported as `CHAPTER_CHANGED` when the chapter was deleted, replaced or rewritten meanwhile
     * (the usual reason a served file vanishes under the build), unless the rewrite was cancelled.
     */
    private fun <T> building(
        chapter: DownloadedChapter,
        destination: Path,
        original: ValidatedOutput,
        cancelled: () -> Boolean,
        action: () -> T,
    ): T =
        try {
            action()
        } catch (failure: Exception) {
            val changed =
                !(failure is FileFailure && failure.code == ChapterOutputRewrite.CHAPTER_CHANGED) &&
                    !runCatching(cancelled).getOrDefault(false) &&
                    runCatching { !current(chapter) || !unchanged(destination, chapter.cbz, original.manifestBytes) }.getOrDefault(false)
            if (changed) throw FileFailure(ChapterOutputRewrite.CHAPTER_CHANGED).apply { initCause(failure) }
            throw failure
        }

    /** Whether the downloaded chapter still exists with [chapter]'s path and format. */
    private fun current(chapter: DownloadedChapter): Boolean =
        records(chapter.id)?.let { it.relativePath == chapter.relativePath && it.format == chapter.format } == true

    /**
     * Runs [swap] holding [chapter]'s guard, once the downloaded chapter still exists with the same
     * path and format and its output still holds the manifest bytes [original] validated.
     */
    private fun <T> swapping(
        chapter: DownloadedChapter,
        destination: Path,
        original: ValidatedOutput,
        cancelled: () -> Boolean,
        swap: () -> T,
    ): T =
        guard.locked(chapter.id) {
            reached(RewriteStep.GUARDED)
            if (!current(chapter) || !unchanged(destination, chapter.cbz, original.manifestBytes)) {
                throw FileFailure(ChapterOutputRewrite.CHAPTER_CHANGED)
            }
            files.checkCancellation(cancelled)
            reached(RewriteStep.CHECKED)
            swap()
        }

    /** Whether the output at [destination] is still there, of its format, with exactly the [manifest] bytes. */
    private fun unchanged(
        destination: Path,
        cbz: Boolean,
        manifest: ByteArray,
    ): Boolean =
        try {
            val attributes = Files.readAttributes(destination, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            (if (cbz) attributes.isRegularFile else attributes.isDirectory) &&
                files.manifestBytes(destination, cbz).contentEquals(manifest)
        } catch (_: NoSuchFileException) {
            false
        } catch (_: ZipException) {
            false
        } catch (_: FileFailure) {
            false
        }

    /**
     * The folder swap: a durable marker, the original to `old/`, the new output to its place, then the
     * leftovers. [state] tells the caller whether the original is out of its place, in which case the
     * work folder must survive for [settle].
     */
    private fun swapFolder(
        chapter: DownloadedChapter,
        work: Path,
        fresh: Path,
        destination: Path,
        state: SwapState,
    ) {
        val old = work.resolve(OLD)
        write(work.resolve(MARKER), marker(chapter.relativePath))
        reached(RewriteStep.MARKER_WRITTEN)
        try {
            Files.move(destination, old, ATOMIC_MOVE)
        } catch (failure: Throwable) {
            if (Files.exists(old, NOFOLLOW_LINKS)) {
                state.stranded = true
                putBack(old, destination, state, failure)
            }
            throw failure
        }
        state.stranded = true
        reached(RewriteStep.ORIGINAL_MOVED)
        try {
            files.rejectLinks(destination.parent)
            Files.createDirectories(destination.parent)
            Files.move(fresh, destination, ATOMIC_MOVE)
        } catch (failure: Throwable) {
            if (Files.exists(destination, NOFOLLOW_LINKS)) {
                state.stranded = false
            } else {
                putBack(old, destination, state, failure)
            }
            throw failure
        }
        // The new output is in place; the original and the marker are leftovers of the work folder.
        state.stranded = false
        reached(RewriteStep.REPLACED)
    }

    /** Moves the original back from [old] after a failed swap; if that fails too, the work folder stays for [settle]. */
    private fun putBack(
        old: Path,
        destination: Path,
        state: SwapState,
        failure: Throwable,
    ) {
        try {
            Files.createDirectories(destination.parent)
            Files.move(old, destination, ATOMIC_MOVE)
            state.stranded = false
        } catch (undo: Throwable) {
            failure.addSuppressed(undo)
        }
    }

    /**
     * Settles a work folder of [id] left by an earlier rewrite in this process (a container marker
     * whose original could not be deleted, say), holding the chapter's guard. A folder that cannot be
     * settled stops the new rewrite: `UNRESOLVED_REWRITE`, or the failure of a deletion.
     */
    private fun settleBefore(id: String) {
        for (work in files.works("$WORK_PREFIX$id")) {
            val settlement = guard.locked(id) { settle(id, work) }
            if (settlement.outcome == Outcome.KEPT) throw FileFailure(UNRESOLVED)
        }
    }

    /**
     * Settles the work folder [work] of an interrupted rewrite of [id], never following links, while
     * the caller holds the chapter's guard. A container marker is settled first ([settleContainer]);
     * when it is kept nothing else is touched, otherwise the rest of the work folder is settled as a
     * swap ([settleSwap]) and the more significant outcome of the two is reported.
     */
    private fun settle(
        id: String,
        work: Path,
    ): Settlement {
        files.rejectLinks(work)
        val attributes =
            try {
                Files.readAttributes(work, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                return Settlement(Outcome.NONE)
            }
        if (!attributes.isDirectory || attributes.isSymbolicLink || attributes.isOther) {
            OwnedDownloadTree(root).delete(work)
            return Settlement(Outcome.DISCARDED)
        }
        val marker = work.resolve(CONTAINER_MARKER)
        val conversion = if (Files.exists(marker, NOFOLLOW_LINKS)) settleContainer(id, marker) else null
        if (conversion?.outcome == Outcome.KEPT) return conversion
        val swap = settleSwap(id, work)
        return if (conversion == null || swap.outcome in SIGNIFICANT) swap else conversion
    }

    /**
     * Settles the container conversion of [id] that [marker] describes, by the downloaded chapter (D4):
     * - recording the new output (`to`): the original (`from`) is deleted if it is still there, `COMPLETED`;
     * - recording the original: the new output is deleted if it is there, `UNDONE`;
     * - gone (deleted or replaced): both are deleted, `DISCARDED`;
     * - recording another place, or a marker that is unreadable, oversized or names places outside
     *   the layout of [id]: everything is kept untouched and reported, `KEPT`.
     * Only outputs whose manifest names the chapter are deleted ([removeNamed]), never at the path the
     * record names. Once the outputs agree with the record the marker is deleted; a deletion that fails
     * propagates and keeps it.
     */
    private fun settleContainer(
        id: String,
        marker: Path,
    ): Settlement {
        val move = containerMove(marker, id) ?: return Settlement(Outcome.KEPT, "UNREADABLE_CONTAINER_MARKER")
        val record = records(id)
        val outcome =
            when {
                record == null -> {
                    removeNamed(move.from, id, !move.cbz)
                    removeNamed(move.to, id, move.cbz)
                    Outcome.DISCARDED
                }

                record.relativePath == move.toRelative && record.cbz == move.cbz -> {
                    removeNamed(move.from, id, !move.cbz)
                    Outcome.COMPLETED
                }

                record.relativePath == move.fromRelative && record.cbz != move.cbz -> {
                    removeNamed(move.to, id, move.cbz)
                    Outcome.UNDONE
                }

                else -> {
                    return Settlement(Outcome.KEPT, "UNKNOWN_PLACE")
                }
            }
        Files.delete(marker)
        return Settlement(outcome)
    }

    /**
     * The container conversion [marker] describes for [id], or null when it is not a regular file of
     * at most [MARKER_LIMIT] bytes holding version 1 with a `from` and a `to` that are the two
     * containers of the same output of [id] in the layout and a target `format`.
     */
    private fun containerMove(
        marker: Path,
        id: String,
    ): ContainerMove? =
        try {
            val bytes =
                if (Files.isRegularFile(marker, NOFOLLOW_LINKS)) {
                    Files.newInputStream(marker, NOFOLLOW_LINKS).use { it.readNBytes(MARKER_LIMIT + 1) }
                } else {
                    null
                }
            val value = bytes?.takeIf { it.size <= MARKER_LIMIT }?.let { JsonValues.parse(it.toString(Charsets.UTF_8)) }
            val format = value.field("format")
            val cbz =
                when (format?.takeIf { it.isText() }?.let(::scalar)) {
                    OutputFormat.CBZ.name -> true
                    OutputFormat.FOLDER.name -> false
                    else -> null
                }
            if (value == null || cbz == null || value.field("version").intValue() != 1 || !value.field("from").isText() ||
                !value.field("to").isText()
            ) {
                null
            } else {
                val fromRelative = scalar(value.field("from"))
                val toRelative = scalar(value.field("to"))
                // Both are places of the layout for this id, and each is the other's container.
                if (files.counterpart(fromRelative, id, !cbz) != toRelative) {
                    null
                } else {
                    ContainerMove(fromRelative, files.output(fromRelative, id, !cbz), toRelative, files.output(toRelative, id, cbz), cbz)
                }
            }
        } catch (_: Exception) {
            null
        }

    private fun containerMarker(
        from: String,
        to: String,
        cbz: Boolean,
    ): ByteArray =
        ChapterOutputFiles.bytes(
            JsonObject(
                linkedMapOf(
                    "version" to JsonPrimitive(1),
                    "from" to JsonPrimitive(from),
                    "to" to JsonPrimitive(to),
                    "format" to JsonPrimitive(OutputFormat.of(cbz).name),
                ),
            ),
        )

    /**
     * Settles what a swap left in the work folder [work] of [id]:
     * - with the chapter's place occupied (or without a swap marker and without an original in
     *   `old/`), the work folder is only leftovers and is deleted;
     * - with a marker and the place empty, the downloaded chapter is re-read: when it is gone (deleted
     *   or replaced meanwhile) the work folder is deleted with it; otherwise `new/` is moved into the
     *   place if it validates against the downloaded chapter (the swap completes), else the original
     *   `old/` is (the swap is undone), and the rest is deleted;
     * - anything else (an original without a marker, a marker for another place, nothing to put back)
     *   is kept untouched and reported.
     */
    private fun settleSwap(
        id: String,
        work: Path,
    ): Settlement {
        val record = records(id)
        val markerFile = work.resolve(MARKER)
        val marked = Files.isRegularFile(markerFile, NOFOLLOW_LINKS)
        val old = work.resolve(OLD)
        val original = Files.isDirectory(old, NOFOLLOW_LINKS)
        val destination =
            (if (marked) markedPlace(markerFile, id) else null) ?: record?.takeIf { !it.cbz }?.let { place(it.relativePath, id) }
        if ((destination != null && Files.exists(destination, NOFOLLOW_LINKS)) || (!marked && !original)) {
            OwnedDownloadTree(root).delete(work)
            return Settlement(Outcome.DISCARDED)
        }
        if (!marked) return Settlement(Outcome.KEPT, "ORIGINAL_WITHOUT_MARKER")
        if (record == null) {
            // The downloaded chapter was deleted or replaced: its output goes with it, as it would have in its place.
            OwnedDownloadTree(root).delete(work)
            return Settlement(Outcome.DISCARDED)
        }
        if (destination == null || record.cbz || record.relativePath != files.relative(destination)) {
            return Settlement(Outcome.KEPT, "UNKNOWN_PLACE")
        }
        val fresh = work.resolve(NEW_FOLDER)
        val chosen =
            when {
                Files.isDirectory(fresh, NOFOLLOW_LINKS) && validates(fresh, record) -> fresh
                original -> old
                else -> return Settlement(Outcome.KEPT, "NOTHING_TO_RESTORE")
            }
        files.rejectLinks(destination.parent)
        Files.createDirectories(destination.parent)
        Files.move(chosen, destination, ATOMIC_MOVE)
        runCatching { OwnedDownloadTree(root).delete(work) }
        return Settlement(if (chosen == fresh) Outcome.COMPLETED else Outcome.UNDONE)
    }

    /** Whether the folder [path] validates as the output of [record]. */
    private fun validates(
        path: Path,
        record: DownloadedChapter,
    ): Boolean =
        try {
            files.validate(path, ExpectedOutput(record.id, ManifestIdentity.of(record), cbz = false))
            true
        } catch (_: Exception) {
            false
        }

    /** The place a swap marker names for [id], or null when the marker is unreadable or names no folder of the layout. */
    private fun markedPlace(
        marker: Path,
        id: String,
    ): Path? =
        try {
            val bytes = Files.newInputStream(marker, NOFOLLOW_LINKS).use { it.readNBytes(MARKER_LIMIT + 1) }
            if (bytes.size > MARKER_LIMIT) {
                null
            } else {
                val value = JsonValues.parse(bytes.toString(Charsets.UTF_8))
                if (value.field("version").intValue() != 1 || !value.field("relativePath").isText()) {
                    null
                } else {
                    place(scalar(value.field("relativePath")), id)
                }
            }
        } catch (_: Exception) {
            null
        }

    private fun place(
        relativePath: String,
        id: String,
    ): Path? =
        try {
            files.output(relativePath, id, cbz = false)
        } catch (_: FileFailure) {
            null
        }

    private fun marker(relativePath: String): ByteArray =
        ChapterOutputFiles.bytes(
            JsonObject(
                linkedMapOf(
                    "version" to JsonPrimitive(1),
                    "relativePath" to JsonPrimitive(relativePath),
                    "state" to JsonPrimitive("SWAPPING"),
                ),
            ),
        )

    /**
     * Builds the new archive with the shared [ChapterArchiveWriter]: the images in manifest order, the
     * declared `ComicInfo.xml`, then the manifest.
     */
    private fun buildArchive(
        destination: Path,
        work: Path,
        original: ValidatedOutput,
        edit: ((JsonObject) -> JsonObject)?,
        transformation: OutputEntryTransformation?,
        comicInfo: ByteArray?,
        cancelled: () -> Boolean,
    ): Built {
        val target = work.resolve(NEW_ARCHIVE)
        val inputs = work.resolve(INPUT)
        val scratch = work.resolve(SCRATCH)
        if (transformation != null) Files.createDirectory(inputs)
        val items = items(original.manifest)
        val written = ArrayList<JsonElement>(items.size)
        var replaced = 0
        val metadata = comicInfo?.let(ComicInfoEntry::of) ?: ComicInfoEntry.declared(original.manifest)
        ZipFile(destination.toFile()).use { source ->
            archives.write(target, metadata, cancelled) {
                for ((index, file) in original.files.withIndex()) {
                    files.checkCancellation(cancelled)
                    val stored = source.getEntry(file.name) ?: throw FileFailure("MISSING_OUTPUT_FILE")
                    if (transformation == null) {
                        copy(file.name) { source.getInputStream(stored) }
                        written += items[index]
                        continue
                    }
                    // Only this image leaves the archive, as the transformation's input.
                    val input = inputs.resolve(file.name)
                    copyEntry(source.getInputStream(stored), input, cancelled, durable = false)
                    val decided = decide(transformation, index, original.files.size, file, items[index], input, scratch, cancelled)
                    if (decided.replaced) replaced++
                    copy(decided.name) { Files.newInputStream(decided.content, NOFOLLOW_LINKS) }
                    written += decided.item
                    Files.delete(input)
                    OwnedDownloadTree(root).delete(scratch)
                }
                if (comicInfo != null) {
                    write(ComicInfoWriter.NAME, comicInfo)
                } else if (metadata != null) {
                    val stored = source.getEntry(ComicInfoWriter.NAME) ?: throw FileFailure("INVALID_OUTPUT_FILE")
                    copy(ComicInfoWriter.NAME) { source.getInputStream(stored) }
                }
                write(ChapterOutputFiles.MANIFEST, manifest(original.manifest, edit, written))
            }
        }
        return Built(target, replaced)
    }

    /** Builds the new folder: a copy of every image (replaced or kept), the declared `ComicInfo.xml` and the manifest. */
    private fun buildFolder(
        destination: Path,
        work: Path,
        original: ValidatedOutput,
        edit: ((JsonObject) -> JsonObject)?,
        transformation: OutputEntryTransformation,
        comicInfo: ByteArray?,
        cancelled: () -> Boolean,
    ): Built {
        val fresh = work.resolve(NEW_FOLDER).also { Files.createDirectory(it) }
        val scratch = work.resolve(SCRATCH)
        val items = items(original.manifest)
        val written = ArrayList<JsonElement>(items.size)
        var replaced = 0
        for ((index, file) in original.files.withIndex()) {
            files.checkCancellation(cancelled)
            // The copy in the new folder is the transformation's input: the served file is only read.
            val copy = fresh.resolve(file.name)
            copyEntry(fromFolder(destination, file.name), copy, cancelled, durable = false)
            val decided = decide(transformation, index, original.files.size, file, items[index], copy, scratch, cancelled)
            val placed =
                if (decided.replaced) {
                    replaced++
                    Files.delete(copy)
                    Files.move(decided.content, fresh.resolve(decided.name))
                } else {
                    copy
                }
            archiveEntry(decided.name)
            force(placed)
            written += decided.item
            OwnedDownloadTree(root).delete(scratch)
        }
        if (comicInfo != null) {
            write(fresh.resolve(ComicInfoWriter.NAME), comicInfo)
            archiveEntry(ComicInfoWriter.NAME)
        } else if (ComicInfoEntry.declared(original.manifest) != null) {
            copyEntry(fromFolder(destination, ComicInfoWriter.NAME), fresh.resolve(ComicInfoWriter.NAME), cancelled, durable = true)
            archiveEntry(ComicInfoWriter.NAME)
        }
        write(fresh.resolve(ChapterOutputFiles.MANIFEST), manifest(original.manifest, edit, written))
        archiveEntry(ChapterOutputFiles.MANIFEST)
        return Built(fresh, replaced)
    }

    /**
     * Builds `new.cbz` from the folder [from] with the shared [ChapterArchiveWriter]: each image in
     * manifest order (reporting [progress]), the declared `ComicInfo.xml`, then [manifest].
     */
    private fun pack(
        from: Path,
        work: Path,
        original: ValidatedOutput,
        manifest: ByteArray,
        progress: (done: Int, total: Int) -> Unit,
        cancelled: () -> Boolean,
    ): Path {
        val target = work.resolve(NEW_ARCHIVE)
        val metadata = ComicInfoEntry.declared(original.manifest)
        val total = original.files.size
        archives.write(target, metadata, cancelled) {
            for ((index, file) in original.files.withIndex()) {
                copy(file.name) { fromFolder(from, file.name) }
                progress(index + 1, total)
            }
            if (metadata != null) copy(ComicInfoWriter.NAME) { fromFolder(from, ComicInfoWriter.NAME) }
            write(ChapterOutputFiles.MANIFEST, manifest)
        }
        return target
    }

    /**
     * Builds `new/` from the CBZ [from]: each image in manifest order (reporting [progress]) and the
     * declared `ComicInfo.xml` copied into new files forced to disk ([copyEntry]), then [manifest] last.
     */
    private fun unpack(
        from: Path,
        work: Path,
        original: ValidatedOutput,
        manifest: ByteArray,
        progress: (done: Int, total: Int) -> Unit,
        cancelled: () -> Boolean,
    ): Path {
        val fresh = work.resolve(NEW_FOLDER).also { Files.createDirectory(it) }
        val total = original.files.size
        ZipFile(from.toFile()).use { source ->
            for ((index, file) in original.files.withIndex()) {
                files.checkCancellation(cancelled)
                val stored = source.getEntry(file.name) ?: throw FileFailure("MISSING_OUTPUT_FILE")
                archiveEntry(file.name)
                copyEntry(source.getInputStream(stored), fresh.resolve(file.name), cancelled, durable = true)
                progress(index + 1, total)
            }
            if (ComicInfoEntry.declared(original.manifest) != null) {
                val stored = source.getEntry(ComicInfoWriter.NAME) ?: throw FileFailure("INVALID_OUTPUT_FILE")
                archiveEntry(ComicInfoWriter.NAME)
                copyEntry(source.getInputStream(stored), fresh.resolve(ComicInfoWriter.NAME), cancelled, durable = true)
            }
        }
        archiveEntry(ChapterOutputFiles.MANIFEST)
        write(fresh.resolve(ChapterOutputFiles.MANIFEST), manifest)
        return fresh
    }

    /**
     * Asks [transformation] about image [index] of [count] (its private copy is [input]) with an empty
     * [scratch]; a replacement must be a regular file directly in [scratch] whose header announces
     * the declared format, and is named with the image's prefix and that format's extension (D5).
     */
    private fun decide(
        transformation: OutputEntryTransformation,
        index: Int,
        count: Int,
        file: ManifestFile,
        item: JsonElement,
        input: Path,
        scratch: Path,
        cancelled: () -> Boolean,
    ): Decided {
        Files.createDirectory(scratch)
        val entry = OutputRewriteEntry(index, file.page, file.part, file.name, file.bytes, file.checksum, count)
        return when (val decision = transformation.transform(entry, input, scratch, cancelled)) {
            OutputRewriteDecision.Keep -> {
                Decided(file.name, item, input, replaced = false)
            }

            is OutputRewriteDecision.Replace -> {
                val replacement = replacement(decision, scratch)
                val name = "${entry.stem}.${decision.format.extension}"
                if (!name.matches(ChapterOutputFiles.FILE_NAME)) throw FileFailure(ChapterOutputRewrite.INVALID_REPLACEMENT)
                val bytes = Files.size(replacement)
                val checksum = files.digest(Files.newInputStream(replacement, NOFOLLOW_LINKS))
                val fields = item as? JsonObject ?: throw FileFailure("INVALID_OUTPUT_MANIFEST")
                val updated =
                    JsonObject(
                        fields.mapValues { (key, value) ->
                            when (key) {
                                "name" -> JsonPrimitive(name)
                                "bytes" -> JsonPrimitive(bytes)
                                "checksum" -> JsonPrimitive(checksum)
                                else -> value
                            }
                        },
                    )
                Decided(name, updated, replacement, replaced = true)
            }
        }
    }

    /** The replacement file of [decision], refused unless it is a non-empty regular file of [scratch] in the announced format. */
    private fun replacement(
        decision: OutputRewriteDecision.Replace,
        scratch: Path,
    ): Path {
        val file = decision.file.toAbsolutePath().normalize()
        if (file.parent != scratch) throw FileFailure(ChapterOutputRewrite.INVALID_REPLACEMENT)
        files.rejectLinks(file)
        val attributes =
            try {
                Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                throw FileFailure(ChapterOutputRewrite.INVALID_REPLACEMENT)
            }
        if (!attributes.isRegularFile || attributes.size() <= 0) throw FileFailure(ChapterOutputRewrite.INVALID_REPLACEMENT)
        val head = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(ImageHeaders.HEADER_LIMIT) }
        if (ImageHeaders.detect(head)?.let(ImageFormat::ofExtension) != decision.format) {
            throw FileFailure(ChapterOutputRewrite.INVALID_REPLACEMENT)
        }
        return file
    }

    /**
     * The new manifest: [original]'s fields in their order, changed by [edit], with `files` replaced
     * by [items] (each item keeps its field order; only replaced images have a new name, size and
     * checksum). Every other field (`downloadId`, `chapter`, `sourcePageCount`,
     * `outputFileCount`, `options`, `sourceChecksums`, `metadata`, `warnings`) stays as it was.
     */
    private fun manifest(
        original: JsonObject,
        edit: ((JsonObject) -> JsonObject)?,
        items: List<JsonElement>?,
    ): ByteArray {
        val edited = edit?.invoke(original) ?: original
        val value =
            if (items ==
                null
            ) {
                edited
            } else {
                JsonObject(edited.mapValues { (key, value) -> if (key == FILES) JsonArray(items) else value })
            }
        val bytes = ChapterOutputFiles.bytes(value)
        if (bytes.size > ChapterOutputFiles.MANIFEST_LIMIT) throw FileFailure("OUTPUT_MANIFEST_LIMIT")
        return bytes
    }

    /** The `ComicInfo.xml` the validated [original] output at [destination] declares, or null when it declares none. */
    private fun comicInfo(
        destination: Path,
        cbz: Boolean,
        original: ValidatedOutput,
    ): ByteArray? {
        val declared = ComicInfoEntry.declared(original.manifest) ?: return null
        val limit = declared.bytes.toInt()
        if (!cbz) return fromFolder(destination, ComicInfoWriter.NAME).use { it.readNBytes(limit) }
        return ZipFile(destination.toFile()).use { zip ->
            val entry = zip.getEntry(ComicInfoWriter.NAME) ?: throw FileFailure("INVALID_OUTPUT_FILE")
            zip.getInputStream(entry).use { it.readNBytes(limit) }
        }
    }

    /** [manifest] declaring [comicInfo] as its metadata file. */
    private fun withMetadata(
        manifest: JsonObject,
        comicInfo: ByteArray,
    ): JsonObject =
        JsonObject(
            manifest.mapValues { (key, value) ->
                if (key ==
                    METADATA
                ) {
                    ComicInfoEntry.of(comicInfo).manifestField()
                } else {
                    value
                }
            },
        )

    private fun items(manifest: JsonObject): JsonArray = manifest[FILES] as? JsonArray ?: throw FileFailure("INVALID_OUTPUT_MANIFEST")

    /**
     * Copies one entry of an output, read from [input] (a file of a folder through [fromFolder], or an
     * entry of a CBZ), into the new file [target] (`CREATE_NEW`, never replacing a file), checking the
     * cancellation between buffers, and forces it to disk when [durable]. Closes [input]. The rewrite
     * of a folder copies each image and its `ComicInfo.xml` through it, the rewrite of a CBZ
     * extracts the input of each transformed image, and the conversion of a CBZ to a folder copies
     * each of its entries.
     */
    private fun copyEntry(
        input: InputStream,
        target: Path,
        cancelled: () -> Boolean,
        durable: Boolean,
    ) {
        input.use { Files.newOutputStream(target, CREATE_NEW, WRITE).use { output -> files.copy(it, output, cancelled) } }
        if (durable) force(target)
    }

    /** Opens the regular file [name] of the output folder [folder], never through a link. */
    private fun fromFolder(
        folder: Path,
        name: String,
    ): InputStream {
        val source = folder.resolve(name)
        files.rejectLinks(source)
        if (!Files.isRegularFile(source, NOFOLLOW_LINKS)) throw FileFailure("MISSING_OUTPUT_FILE")
        return Files.newInputStream(source, NOFOLLOW_LINKS)
    }

    private fun write(
        path: Path,
        bytes: ByteArray,
    ) {
        Files.write(path, bytes, CREATE_NEW, WRITE)
        force(path)
    }

    private fun force(path: Path) {
        FileChannel.open(path, WRITE).use { it.force(true) }
    }

    private fun work(id: String): Path = files.owned("${ChapterOutputFiles.PROCESSING}/$WORK_PREFIX$id")

    internal companion object {
        /** The work folders of the rewrites running in this process, whatever rewriter instance runs them. */
        private val active: MutableSet<Path> = ConcurrentHashMap.newKeySet()

        const val WORK_PREFIX = "rewrite-"
        const val MARKER = "swap.json"
        const val CONTAINER_MARKER = "container.json"
        const val OLD = "old"
        const val NEW_FOLDER = "new"
        const val NEW_ARCHIVE = "new.cbz"
        const val INPUT = "input"
        const val SCRATCH = "scratch"
        const val FILES = "files"
        const val METADATA = "metadata"

        /** Copies every image as it is, for a rewrite that changes only the metadata. */
        private val KEEP_IMAGES = OutputEntryTransformation { _, _, _, _ -> OutputRewriteDecision.Keep }
        const val UNRESOLVED = "UNRESOLVED_REWRITE"
        const val MARKER_LIMIT = 64 * 1024

        /** The outcomes of a swap settlement that outweigh a container settlement in the same work folder. */
        private val SIGNIFICANT = setOf(Outcome.COMPLETED, Outcome.UNDONE, Outcome.KEPT)
    }
}
