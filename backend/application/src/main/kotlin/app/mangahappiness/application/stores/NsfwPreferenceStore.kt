package app.mangahappiness.application.stores

/** Whether OPDS feeds hide NSFW works, keyed by the owner's public ID. */
interface NsfwPreferenceStore {
    fun hideNsfwOpds(userId: String): Boolean

    fun saveHideNsfwOpds(
        userId: String,
        hide: Boolean,
    )
}
