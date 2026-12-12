package app.mangahappiness.application.stores

import app.mangahappiness.application.models.TrackerAuthorization

/** Pending OAuth authorizations; [take] removes the state, so each one is used at most once. */
interface TrackerAuthorizationStore {
    fun save(authorization: TrackerAuthorization)

    fun take(state: String): TrackerAuthorization?
}
