package app.mangahappiness.domain.models.reader

/**
 * The work a customization belongs to: the library entry while the work is in the library, which
 * survives migration and detachment, otherwise the source and upstream work id.
 */
sealed interface ReaderWorkKey {
    data class Library(
        val libraryId: String,
    ) : ReaderWorkKey {
        init {
            if (libraryId.isBlank()) throw ReaderRuleViolation(ReaderRuleViolation.INVALID_WORK)
        }
    }

    data class Source(
        val sourceId: String,
        val mangaId: String,
    ) : ReaderWorkKey {
        init {
            if (sourceId.isBlank() || mangaId.isBlank()) throw ReaderRuleViolation(ReaderRuleViolation.INVALID_WORK)
        }
    }
}
