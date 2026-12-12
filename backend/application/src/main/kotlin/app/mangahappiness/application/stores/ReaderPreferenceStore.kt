package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.reader.ReaderOptions
import app.mangahappiness.domain.models.reader.ReaderWorkKey

/**
 * Reader defaults and per-work customizations of each user, keyed by the user's public id. Rows
 * are removed with their user; the library repository keeps customizations with their work when it
 * adds or removes library entries.
 */
interface ReaderPreferenceStore {
    /** The saved default, or null when the user never saved one. */
    fun defaults(userId: String): ReaderOptions?

    fun saveDefaults(
        userId: String,
        options: ReaderOptions,
    )

    fun customization(
        userId: String,
        work: ReaderWorkKey,
    ): ReaderOptions?

    /** Creates or replaces the full option set of one work. */
    fun saveCustomization(
        userId: String,
        work: ReaderWorkKey,
        options: ReaderOptions,
    )

    /** False when the work had no customization. */
    fun deleteCustomization(
        userId: String,
        work: ReaderWorkKey,
    ): Boolean

    /** Deletes every customization of the user in one transaction and returns how many there were. */
    fun deleteCustomizations(userId: String): Int
}
