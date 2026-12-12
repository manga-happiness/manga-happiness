package app.mangahappiness.application.models

import java.io.InputStream

/** A backup file to stream as stored: its [name], size and an [input] the caller closes. */
class BackupFileContent(
    val name: String,
    val bytes: Long,
    val input: InputStream,
)
