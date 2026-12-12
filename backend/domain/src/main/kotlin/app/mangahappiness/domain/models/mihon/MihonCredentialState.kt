package app.mangahappiness.domain.models.mihon

/** The review state of a tracker credential found in a personal backup. */
enum class MihonCredentialState {
    /** Found in the file; nothing was asked to the provider yet. */
    FOUND,

    /** The provider accepted it and named the external account. */
    VALID,

    /** The provider refused it (expired, revoked or issued for another client). */
    REJECTED,

    /** Valid, but the user is already connected to another account of this provider. */
    DIVERGENT,

    /** The user confirmed it and the connection was saved. */
    ACCEPTED,
}
