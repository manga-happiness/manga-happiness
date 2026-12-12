package app.mangahappiness.application.stores

import app.mangahappiness.application.models.LanguagePreference

/** Interface language preference of each user, keyed by the user's public id. */
interface LanguagePreferenceStore {
    fun language(userId: String): LanguagePreference

    fun saveLanguage(
        userId: String,
        preference: LanguagePreference,
    )
}
