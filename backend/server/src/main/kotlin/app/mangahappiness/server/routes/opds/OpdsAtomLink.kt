package app.mangahappiness.server.routes.opds

/**
 * A link of an OPDS feed or entry. [href] is an absolute path under the deployment prefix, never with
 * an origin. The `pse:*` attributes exist only on a page stream link: [pseCount] images, numbered from
 * 0 in the `{pageNumber}` of [href]; [pseLastRead] from 1 and [pseLastReadDate] for a chapter in progress.
 */
internal data class OpdsAtomLink(
    val rel: String,
    val href: String,
    val type: String,
    val title: String? = null,
    val pseCount: Int? = null,
    val pseLastRead: Int? = null,
    val pseLastReadDate: Long? = null,
)
