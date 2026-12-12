package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.library.WorkNsfw

/** The one rule for whether a work is NSFW; the library list queries express the same rule in SQL. */
object WorkNsfwBusinessService {
    /**
     * The work's own Yes or No when set; otherwise what its installed source declares
     * ([sourceNsfw], null without an installed source), which is not NSFW when absent.
     */
    fun effective(
        own: WorkNsfw,
        sourceNsfw: Boolean?,
    ): Boolean =
        when (own) {
            WorkNsfw.YES -> true
            WorkNsfw.NO -> false
            WorkNsfw.INHERIT -> sourceNsfw == true
        }

    /** Whether the library work [entry] is NSFW: its own value, or its installed source's. */
    fun effective(entry: LibraryEntry): Boolean = effective(entry.nsfw, entry.sourceNsfw)

    /** What an admission stores: a copy of the source's value when propagating, otherwise inherit. */
    fun admitted(
        propagate: Boolean,
        sourceNsfw: Boolean?,
    ): WorkNsfw = if (propagate) WorkNsfw.copyOf(sourceNsfw == true) else WorkNsfw.INHERIT
}
