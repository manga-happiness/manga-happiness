package app.mangahappiness.application.stores

/** "Permitir OPDS" of "Configurações do servidor": whether the server serves the OPDS catalog. */
interface OpdsSettingsStore {
    /** True unless an administrator turned the catalog off; on for a new server. */
    fun opdsAllowed(): Boolean

    fun saveOpdsAllowed(allowed: Boolean)
}
