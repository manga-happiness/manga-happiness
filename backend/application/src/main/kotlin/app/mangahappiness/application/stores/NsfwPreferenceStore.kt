package app.mangahappiness.application.stores

/**
 * Whether each user hides NSFW works in lists by default, and whether OPDS feeds hide them, keyed by
 * the user's public id.
 */
interface NsfwPreferenceStore {
    fun hideNsfw(userId: String): Boolean

    fun saveHideNsfw(
        userId: String,
        hide: Boolean,
    )

    fun hideNsfwOpds(userId: String): Boolean

    fun saveHideNsfwOpds(
        userId: String,
        hide: Boolean,
    )
}
