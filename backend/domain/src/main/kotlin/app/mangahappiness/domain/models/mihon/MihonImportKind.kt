package app.mangahappiness.domain.models.mihon

/** Which import a session is: into the caller's own collection, or into the shared server catalog. */
enum class MihonImportKind(
    val wire: String,
) {
    PERSONAL("personal"),
    SERVER("server"),
}
