package app.mangahappiness.domain.models.imports

/** An uploaded CBZ or ZIP archive, or a folder whose images were uploaded with their relative paths. */
enum class ImportItemKind {
    ARCHIVE,
    FOLDER,
}
