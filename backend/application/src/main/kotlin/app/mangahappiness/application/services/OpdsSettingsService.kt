package app.mangahappiness.application.services

import app.mangahappiness.application.stores.OpdsSettingsStore

/**
 * "Permitir OPDS": administrators turn the OPDS catalog on or off without a restart; every OPDS
 * request reads the saved choice, and any signed-in user may learn whether the catalog is served.
 */
class OpdsSettingsService(
    private val store: OpdsSettingsStore,
) {
    fun allowed(): Boolean = store.opdsAllowed()

    fun save(allowed: Boolean): Boolean = allowed.also(store::saveOpdsAllowed)
}
