package app.mangahappiness.application.services

import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.TrackerProvider
import app.mangahappiness.application.models.TrackerClient
import app.mangahappiness.application.models.TrackerClientInfo
import app.mangahappiness.application.models.TrackerTestResult
import app.mangahappiness.application.stores.TrackerClientStore
import app.mangahappiness.domain.models.tracker.TrackerRuleViolation

/**
 * The OAuth clients administrators register for the providers that need one; the others are listed
 * as needing nothing. The client id can be
 * read back; the secret is write-only. Changing a client leaves existing connections alone: their
 * tokens belong to the old client and expire at their next renewal.
 */
class TrackerClientService(
    providers: List<TrackerProvider>,
    private val store: TrackerClientStore,
) {
    private val all = providers
    private val providers = providers.filter { it.requiresClient }.associateBy { it.id }

    fun clients(): List<TrackerClientInfo> =
        all.map { provider ->
            if (!provider.requiresClient) return@map TrackerClientInfo(provider.id, provider.name, null, false, required = false)
            val client = store.client(provider.id)
            TrackerClientInfo(provider.id, provider.name, client?.clientId, client?.clientSecret != null)
        }

    /** Saves the client; a null [clientSecret] with [keepSecret] keeps the saved one. */
    fun save(
        providerId: String,
        clientId: String,
        clientSecret: String?,
        keepSecret: Boolean,
    ): TrackerClientInfo {
        val provider = provider(providerId)
        val id = clientId.trim()
        val secret = clientSecret?.trim()?.ifEmpty { null }
        if (id.isEmpty() || id.length > MAX_ID ||
            id.any(Char::isWhitespace)
        ) {
            throw TrackerRuleViolation(TrackerRuleViolation.INVALID_CLIENT)
        }
        if (secret != null && (secret.length > MAX_SECRET || secret.any(Char::isWhitespace))) {
            throw TrackerRuleViolation(TrackerRuleViolation.INVALID_CLIENT)
        }
        store.save(provider.id, id, secret, keepSecret && secret == null)
        return clients().first { it.provider == provider.id }
    }

    fun delete(providerId: String) {
        store.delete(provider(providerId).id)
    }

    /**
     * Checks a client with the provider without any user account and without saving it: the typed
     * [clientId] (and [clientSecret], else the saved one) when given, otherwise the saved client.
     */
    fun test(
        providerId: String,
        clientId: String? = null,
        clientSecret: String? = null,
    ): TrackerTestResult {
        val provider = provider(providerId)
        val saved = store.client(provider.id)
        val typed = clientId?.trim()?.ifEmpty { null }
        if (typed != null &&
            (typed.length > MAX_ID || typed.any(Char::isWhitespace))
        ) {
            throw TrackerRuleViolation(TrackerRuleViolation.INVALID_CLIENT)
        }
        val client =
            typed?.let { TrackerClient(it, clientSecret?.trim()?.ifEmpty { null } ?: saved?.clientSecret) }
                ?: saved
                ?: throw TrackerRuleViolation(TrackerRuleViolation.PROVIDER_UNAVAILABLE)
        return try {
            provider.testClient(client)
            TrackerTestResult(TrackerTestResult.VALID)
        } catch (failure: TrackerFailure) {
            when (failure.code) {
                TrackerFailure.INVALID_CREDENTIALS, TrackerFailure.AUTHENTICATION_REQUIRED -> TrackerTestResult(TrackerTestResult.INVALID)
                else -> TrackerTestResult(TrackerTestResult.UNAVAILABLE)
            }
        }
    }

    private fun provider(id: String): TrackerProvider = providers[id] ?: throw TrackerRuleViolation(TrackerRuleViolation.UNKNOWN_PROVIDER)

    private companion object {
        const val MAX_ID = 256
        const val MAX_SECRET = 512
    }
}
