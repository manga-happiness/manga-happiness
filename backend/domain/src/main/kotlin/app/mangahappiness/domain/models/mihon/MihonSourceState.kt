package app.mangahappiness.domain.models.mihon

/** How an upstream source of the backup resolved to the installed sources. */
enum class MihonSourceState {
    MATCHED,
    AMBIGUOUS,
    MISSING,
}
