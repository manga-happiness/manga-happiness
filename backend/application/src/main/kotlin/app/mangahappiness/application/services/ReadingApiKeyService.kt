package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.models.IssuedReadingApiKey
import app.mangahappiness.application.models.ReadingClient
import app.mangahappiness.application.stores.ReadingApiKeyStore
import app.mangahappiness.domain.models.apikey.OpdsAutomation
import app.mangahappiness.domain.models.apikey.OpdsKeyOptions
import app.mangahappiness.domain.models.apikey.ReadingApiKey
import app.mangahappiness.domain.models.apikey.ReadingApiKeyRuleViolation
import app.mangahappiness.domain.models.apikey.ReadingApiKeyScope
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.services.OpdsAutomationBusinessService
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/**
 * Personal keys of the reading API. A key is [PREFIX] followed by 256 random bits; only its SHA-256
 * hash is stored. Revoking a key deletes it. Every authentication reads the key and its owner again,
 * so a revoked key, a disabled account or a removed account stops authorizing the next request. A key authenticates
 * only the APIs its scopes grant (the reading API, the OPDS catalog): it never opens a session. Its OPDS
 * options keep the automations the owner's role or tracker connections ([connections], by id) no
 * longer allow, so they apply again when allowed; a save may add only items offered now.
 */
class ReadingApiKeyService(
    private val keys: ReadingApiKeyStore,
    private val connections: (String) -> List<String> = { emptyList() },
    private val clock: () -> Long = System::currentTimeMillis,
    private val ids: () -> String = { UUID.randomUUID().toString() },
    private val random: SecureRandom = SecureRandom(),
) {
    fun create(
        userId: String,
        name: String,
        scopes: List<String> = listOf(ReadingApiKeyScope.READING.wire),
        role: UserRole = UserRole.READER,
        opds: OpdsKeyOptions = OpdsKeyOptions(),
    ): IssuedReadingApiKey {
        val options = opds.copy(automations = allowed(userId, role, emptySet(), opds.automations))
        val key = ReadingApiKey(ids(), userId, name.trim(), clock(), scopes.map(ReadingApiKeyScope::fromWire).toSet(), options)
        val secret = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        keys.issue(key, AuthenticationService.hash(secret))
        return IssuedReadingApiKey(key, secret)
    }

    fun list(userId: String): List<ReadingApiKey> = keys.keys(userId)

    fun setScope(
        userId: String,
        keyId: String,
        scope: String,
        enabled: Boolean,
    ): ReadingApiKey =
        keys.setScope(userId, keyId, ReadingApiKeyScope.fromWire(scope), enabled)
            ?: throw AccountFailure(AccountFailure.API_KEY_NOT_FOUND)

    /**
     * Replaces the OPDS options of one of the caller's keys. Automations the caller's [role] or
     * connections do not offer now are kept as stored; a new one outside the offer is refused.
     */
    fun saveOpds(
        userId: String,
        role: UserRole,
        keyId: String,
        options: OpdsKeyOptions,
    ): ReadingApiKey {
        val current = keys.keys(userId).firstOrNull { it.id == keyId } ?: throw AccountFailure(AccountFailure.API_KEY_NOT_FOUND)
        val automations = allowed(userId, role, current.opds.automations, options.automations)
        return keys.saveOpds(userId, keyId, options.copy(automations = automations))
            ?: throw AccountFailure(AccountFailure.API_KEY_NOT_FOUND)
    }

    /** The OPDS automations offered to [role] with the user's current tracker connections. */
    fun automationChoices(
        userId: String,
        role: UserRole,
    ): List<OpdsAutomation> = OpdsAutomationBusinessService.offered(role, connections(userId))

    /** Revokes (deletes) one of the caller's keys; another user's key is `API_KEY_NOT_FOUND` like a missing one. */
    fun revoke(
        userId: String,
        keyId: String,
    ) {
        if (!keys.revoke(userId, keyId)) throw AccountFailure(AccountFailure.API_KEY_NOT_FOUND)
    }

    /**
     * The account [secret] authenticates for an API needing [scope], or null when it is malformed,
     * unknown (revoked), lacks the scope or its owner is disabled. The client carries the key's OPDS
     * options with only the automations that apply now.
     */
    fun authenticate(
        secret: String?,
        scope: ReadingApiKeyScope = ReadingApiKeyScope.READING,
    ): ReadingClient? {
        if (secret == null || !FORMAT.matches(secret)) return null
        val owner = keys.owner(AuthenticationService.hash(secret)) ?: return null
        if (owner.user.disabled || owner.key.ownerId != owner.user.id) return null
        if (scope !in owner.key.scopes) return null
        val opds =
            if (scope == ReadingApiKeyScope.OPDS) {
                val automations = owner.key.opds.automations
                owner.key.opds.copy(
                    automations =
                        if (automations.isEmpty()) {
                            automations
                        } else {
                            OpdsAutomationBusinessService.effective(automations, owner.user.role, connections(owner.user.id))
                        },
                )
            } else {
                owner.key.opds
            }
        return ReadingClient(owner.user, owner.key.id, opds)
    }

    private fun allowed(
        userId: String,
        role: UserRole,
        stored: Set<OpdsAutomation>,
        requested: Set<OpdsAutomation>,
    ): Set<OpdsAutomation> {
        if (stored.isEmpty() && requested.isEmpty()) return emptySet()
        val offered = automationChoices(userId, role).toSet()
        if (requested.any { it !in offered && it !in stored }) {
            throw ReadingApiKeyRuleViolation(ReadingApiKeyRuleViolation.INVALID_AUTOMATION)
        }
        // Items hidden from the caller now stay as they were; the visible ones follow the request.
        return (requested.filterTo(linkedSetOf()) { it in offered }) + (stored - offered)
    }

    companion object {
        const val PREFIX = "mhk_"
        private val FORMAT = Regex("mhk_[A-Za-z0-9_-]{43}")
    }
}
