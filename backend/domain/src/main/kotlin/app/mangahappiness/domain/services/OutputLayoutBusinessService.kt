package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.download.OutputPlace
import app.mangahappiness.domain.models.download.WorkFolderName
import app.mangahappiness.domain.models.download.WorkFolderOwner
import java.security.MessageDigest

/**
 * The layout of the final outputs under the download folder: `library/<work folder>/<output>`.
 *
 * A work folder is `<work name> [<id>]`, where the id alone identifies it: the library id of a
 * library work, or a short hash of the source and the work for one outside the library. Folders
 * written before (`manga-<name>-<source hash>`) are still read, moved and deleted, never created.
 * An output is `chapter-<chapter name>-<download id>`, with `.cbz` exactly for a CBZ.
 */
object OutputLayoutBusinessService {
    private const val MAX_NAME = 60
    private const val HASH = 8
    private const val UNTITLED = "untitled"
    private const val LEGACY_PREFIX = "manga-"
    private const val OUTPUT_PREFIX = "chapter-"
    private const val CBZ = ".cbz"
    private val identified = Regex(""".* \[[A-Za-z0-9_-]{1,128}]""")

    /** The folder of the work [owner] called [title]. */
    fun folder(
        title: String,
        owner: WorkFolderOwner,
    ): WorkFolderName = WorkFolderName(safe(title) + suffix(owner), title)

    /** The folder the previous layout gave a download of [sourceId] whose work was called [title]. */
    fun legacyFolder(
        title: String,
        sourceId: String,
    ): String = "$LEGACY_PREFIX${safe(title)}-${hash(sourceId)}"

    /** What the folder name of [owner] ends with, whatever its work is called. */
    fun suffix(owner: WorkFolderOwner): String =
        when (owner) {
            is WorkFolderOwner.Library -> " [${owner.libraryId}]"
            is WorkFolderOwner.Source -> " [${hash(owner.work.sourceId)}-${hash(owner.work.mangaId)}]"
        }

    /** The output of the chapter [name] produced under the download [id]. */
    fun output(
        name: String,
        id: String,
        cbz: Boolean,
    ): String = "$OUTPUT_PREFIX${safe(name)}-$id${if (cbz) CBZ else ""}"

    /** Whether [name] is a work folder of the current or the previous layout. */
    fun isFolder(name: String): Boolean =
        isSegment(name) && ((name.startsWith(LEGACY_PREFIX) && name.length > LEGACY_PREFIX.length) || identified.matches(name))

    /** Whether [name] is the output of download [id], a CBZ exactly when [cbz]. */
    fun isOutput(
        name: String,
        id: String,
        cbz: Boolean,
    ): Boolean = isOutput(name) && name.endsWith(if (cbz) "-$id$CBZ" else "-$id")

    /** Whether [name] is an output of any download. */
    fun isOutput(name: String): Boolean = isSegment(name) && name.startsWith(OUTPUT_PREFIX) && name.length > OUTPUT_PREFIX.length

    /** The place [relativePath] names in the layout, or null outside it. */
    fun place(relativePath: String): OutputPlace? {
        val parts = relativePath.split('/')
        if (parts.size != 3 || parts[0] != OutputPlace.LIBRARY || !isFolder(parts[1]) || !isOutput(parts[2])) return null
        return OutputPlace(parts[1], parts[2])
    }

    /** The place [relativePath] names when it is the output of download [id], a CBZ exactly when [cbz]. */
    fun place(
        relativePath: String,
        id: String,
        cbz: Boolean,
    ): OutputPlace? = place(relativePath)?.takeIf { isOutput(it.output, id, cbz) }

    private fun isSegment(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && name.none { it == '/' || it == '\\' || it == '\u0000' }

    private fun safe(value: String): String =
        value
            .filter { it.isLetterOrDigit() || it in " -_" }
            .trim()
            .take(MAX_NAME)
            .trim()
            .ifEmpty { UNTITLED }

    private fun hash(value: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(HASH)
}
