package app.mangahappiness.application.models

import app.mangahappiness.domain.models.imports.ImportItemKind

/** An archive or a folder of images in a session's upload, at its relative [path]. */
data class StagedImportItem(
    val path: String,
    val kind: ImportItemKind,
    val bytes: Long,
)
