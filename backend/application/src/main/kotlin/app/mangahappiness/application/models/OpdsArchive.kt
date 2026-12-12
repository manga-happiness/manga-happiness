package app.mangahappiness.application.models

import java.io.OutputStream

/**
 * A whole chapter for OPDS acquisition, announced as [mediaType] under [fileName]: the [stored] CBZ
 * to send as it is (with its length and ranges), or else [write], which streams a CBZ to an output,
 * stopping when its second argument says the client left.
 */
class OpdsArchive(
    val mediaType: String,
    val fileName: String,
    val stored: StoredChapterArchive?,
    val write: ((OutputStream, () -> Boolean) -> Unit)?,
)
