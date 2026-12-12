package app.mangahappiness.domain.models.apikey

/**
 * A personal key of the reading API, owned by one user. Only its metadata lives here: the secret is
 * shown once when the key is created and only its hash is stored. The scopes grant access to APIs;
 * [opds] says how the key behaves in the OPDS catalog.
 */
data class ReadingApiKey(
    val id: String,
    val ownerId: String,
    val name: String,
    val createdAt: Long,
    val scopes: Set<ReadingApiKeyScope>,
    val opds: OpdsKeyOptions = OpdsKeyOptions(),
) {
    init {
        if (name.isBlank() || name != name.trim() || name.length > MAX_NAME || name.any { it.isISOControl() }) {
            throw ReadingApiKeyRuleViolation(ReadingApiKeyRuleViolation.INVALID_NAME)
        }
    }

    override fun toString(): String = "ReadingApiKey($id)"

    companion object {
        const val MAX_NAME = 100
    }
}
