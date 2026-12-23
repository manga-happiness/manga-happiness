package app.mangahappiness.application.services

import app.mangahappiness.application.models.StoredCover
import app.mangahappiness.application.ports.ImageInspector
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.library.LibraryRuleViolation
import app.mangahappiness.domain.models.library.WorkMetadataEdit
import java.io.InputStream

/**
 * What curators and administrators choose for a library work instead of what its source says: its
 * name, description, alternative names and cover. A work without a source can be edited too, and no
 * source is ever queried here.
 */
class WorkMetadataService(
    private val library: LibraryRepository,
    private val covers: LibraryCoverService,
    private val images: ImageInspector,
) {
    /** Saves [edit] over the metadata the person saw at [revision]; `STALE_WORK_METADATA` when another write came first. */
    fun edit(
        libraryId: String,
        revision: Long,
        edit: WorkMetadataEdit,
    ): LibraryEntry = library.editMetadata(libraryId, revision, edit)

    /**
     * Stores the image read from [input] as the cover of the work. Its type comes from its content,
     * never from a name or a declared type, and reading stops at the size limit. Anything refused
     * or interrupted keeps the previous cover.
     */
    fun uploadCover(
        libraryId: String,
        input: InputStream,
    ): StoredCover {
        val bytes = input.readNBytes(CoverImages.MAX_BYTES + 1)
        if (bytes.size > CoverImages.MAX_BYTES) throw LibraryRuleViolation(COVER_FILE_TOO_LARGE)
        val format = images.inspect(bytes.inputStream())?.format ?: throw LibraryRuleViolation(INVALID_COVER_FILE)
        return covers.upload(libraryId, contentType(format), bytes)
    }

    private fun contentType(format: ImageFormat): String =
        when (format) {
            ImageFormat.JPEG -> "image/jpeg"
            ImageFormat.PNG -> "image/png"
            ImageFormat.GIF -> "image/gif"
            ImageFormat.WEBP -> "image/webp"
            ImageFormat.AVIF -> "image/avif"
        }

    companion object {
        const val INVALID_COVER_FILE = "INVALID_COVER_FILE"
        const val COVER_FILE_TOO_LARGE = "COVER_FILE_TOO_LARGE"
    }
}
