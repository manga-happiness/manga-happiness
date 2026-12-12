package app.mangahappiness.domain.models.mihon

/**
 * The step of an import session: identities are being converted, the user reviews the works,
 * the confirmed works are being applied, or the report is ready.
 */
enum class MihonImportState(
    val open: Boolean,
) {
    CONVERTING(true),
    REVIEW(true),
    APPLYING(true),
    REPORTED(false),
}
