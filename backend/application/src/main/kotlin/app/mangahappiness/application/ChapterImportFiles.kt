package app.mangahappiness.application

import app.mangahappiness.application.models.ImportInspection
import app.mangahappiness.application.models.ReceivedImportFile
import app.mangahappiness.application.models.StagedImportItem
import java.io.InputStream

/**
 * The files of chapter import sessions, kept in a private folder per session under the download
 * staging directory. Paths are relative, validated segment by segment and never followed through
 * links; nothing outside a session folder is read or written.
 */
interface ChapterImportFiles {
    /**
     * Streams one uploaded file to [path] in session [sessionId], replacing a previous upload of the
     * same path. A name is never refused for its characters: it is stored reversibly and listed again
     * exactly as sent. Throws [ChapterImportFailure] `IMPORT_INVALID_PATH`, `IMPORT_NAME_TOO_LONG` or
     * `IMPORT_UNSUPPORTED_FILE` before writing, and `IMPORT_FILE_TOO_LARGE` (leaving nothing behind)
     * beyond [maxBytes].
     */
    fun receive(
        sessionId: String,
        path: String,
        input: InputStream,
        maxBytes: Long,
    ): ReceivedImportFile

    /** The items of the upload: each archive, and each folder that directly holds images, in natural order. */
    fun items(sessionId: String): List<StagedImportItem>

    /** Reads [item] without decoding images: image headers, archive safety, platform manifest and `ComicInfo.xml`. */
    fun inspect(
        sessionId: String,
        item: StagedImportItem,
    ): ImportInspection

    /**
     * Deletes every file of the session except those of the items at [paths]: an archive at its path,
     * or the images directly inside a folder at its path. Used to keep the items that failed.
     */
    fun keep(
        sessionId: String,
        paths: Set<String>,
    )

    /** Deletes every file of the session; a missing session folder is already discarded. */
    fun discard(sessionId: String)

    /** The session folders that exist, to remove the ones no session keeps. */
    fun sessions(): List<String>
}
