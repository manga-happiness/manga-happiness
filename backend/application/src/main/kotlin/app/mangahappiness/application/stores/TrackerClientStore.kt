package app.mangahappiness.application.stores

import app.mangahappiness.application.models.TrackerClient

/** OAuth clients of the providers that need one, kept encrypted. */
interface TrackerClientStore {
    fun client(provider: String): TrackerClient?

    /** Saves the client id; the secret is replaced by [clientSecret] (null clears it) unless [keepSecret]. */
    fun save(
        provider: String,
        clientId: String,
        clientSecret: String?,
        keepSecret: Boolean,
    )

    fun delete(provider: String): Boolean
}
