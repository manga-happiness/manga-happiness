package app.mangahappiness.application.services

import app.mangahappiness.application.models.LanguagePreference
import app.mangahappiness.application.stores.LanguagePreferenceStore

/** Each user's own interface language; new users start with `auto`. */
class LanguageSettings(
    private val store: LanguagePreferenceStore,
) {
    fun read(userId: String): LanguagePreference = store.language(userId)

    fun save(
        userId: String,
        preference: LanguagePreference,
    ): LanguagePreference = preference.also { store.saveLanguage(userId, it) }
}
