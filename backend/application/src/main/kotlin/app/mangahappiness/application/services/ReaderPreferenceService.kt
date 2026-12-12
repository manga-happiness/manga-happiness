package app.mangahappiness.application.services

import app.mangahappiness.application.models.EffectiveReaderPreferences
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.ReaderPreferenceStore
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.reader.ReaderOptions
import app.mangahappiness.domain.models.reader.ReaderRuleViolation
import app.mangahappiness.domain.models.reader.ReaderWorkKey

/**
 * Reader preferences of the signed-in user: a default for every work and customizations created
 * only when the user changes a work in the reader. A work is addressed by the source and upstream
 * work id the reader opened; while it is in the library (bound, migrated or detached) its
 * customization belongs to the library entry.
 */
class ReaderPreferenceService(
    private val store: ReaderPreferenceStore,
    private val library: LibraryRepository,
) {
    fun defaults(userId: String): ReaderOptions = store.defaults(userId) ?: ReaderOptions.DEFAULT

    fun saveDefaults(
        userId: String,
        options: ReaderOptions,
    ): ReaderOptions {
        store.saveDefaults(userId, options)
        return options
    }

    fun effective(
        userId: String,
        sourceId: String,
        mangaId: String,
    ): EffectiveReaderPreferences {
        val custom = store.customization(userId, key(sourceId, mangaId))
        return EffectiveReaderPreferences(custom ?: defaults(userId), custom != null)
    }

    fun customize(
        userId: String,
        sourceId: String,
        mangaId: String,
        options: ReaderOptions,
    ): EffectiveReaderPreferences {
        store.saveCustomization(userId, key(sourceId, mangaId), options)
        return EffectiveReaderPreferences(options, true)
    }

    /** Returns the work to the default; a work without customization is left as it is. */
    fun useDefault(
        userId: String,
        sourceId: String,
        mangaId: String,
    ): EffectiveReaderPreferences {
        store.deleteCustomization(userId, key(sourceId, mangaId))
        return EffectiveReaderPreferences(defaults(userId), false)
    }

    /** "Apply to all works": discards every customization of this user only. */
    fun useDefaultEverywhere(userId: String): Int = store.deleteCustomizations(userId)

    /** The library entry bound to the work, or that once held it (detached or migrated), else the source key. */
    fun key(
        sourceId: String,
        mangaId: String,
    ): ReaderWorkKey {
        if (sourceId.isBlank() || mangaId.isBlank()) throw ReaderRuleViolation(ReaderRuleViolation.INVALID_WORK)
        val entry = library.entry(MangaIdentity(sourceId, mangaId)) ?: library.resolve(sourceId, mangaId)
        return entry?.let { ReaderWorkKey.Library(it.libraryId) } ?: ReaderWorkKey.Source(sourceId, mangaId)
    }
}
