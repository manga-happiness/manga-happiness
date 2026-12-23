package app.mangahappiness.application.models

/**
 * A page of the pending update errors that pass the filters, ordered by reason and title.
 * [groups] and [total] count every one of them, [hiddenNsfw] the works only the NSFW filter left
 * out, and [asOf] is when the newest failure read happened. [next] continues after the page.
 */
data class UpdateErrorPage(
    val groups: List<UpdateErrorGroup>,
    val total: Int,
    val hiddenNsfw: Int,
    val asOf: Long,
    val items: List<UpdateErrorWork>,
    val next: String?,
)
