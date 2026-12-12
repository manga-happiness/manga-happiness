package app.mangahappiness.domain.models.mihon

/**
 * A tracker credential of a personal session as the review shows it: the provider, its state and,
 * once validated, the external account. The secret itself never belongs to this value.
 */
data class MihonCredential(
    val provider: String,
    val state: MihonCredentialState,
    val accountId: String? = null,
    val accountName: String? = null,
)
