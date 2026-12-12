package app.mangahappiness.domain.models.library

/** The NSFW classification a library work keeps: its own Yes or No, or inherited from its installed source. */
enum class WorkNsfw {
    YES,
    NO,
    INHERIT,
    ;

    companion object {
        /** The stored value: `true` Yes, `false` No, `null` inherit. */
        fun of(stored: Boolean?): WorkNsfw =
            when (stored) {
                true -> YES
                false -> NO
                null -> INHERIT
            }

        /** The copy an admission keeps of its source's declaration. */
        fun copyOf(sourceNsfw: Boolean): WorkNsfw = if (sourceNsfw) YES else NO
    }

    /** The stored value: `true` Yes, `false` No, `null` inherit. */
    val stored: Boolean?
        get() =
            when (this) {
                YES -> true
                NO -> false
                INHERIT -> null
            }
}
