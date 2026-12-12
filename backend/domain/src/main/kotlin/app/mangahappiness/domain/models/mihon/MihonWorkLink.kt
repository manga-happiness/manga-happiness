package app.mangahappiness.domain.models.mihon

/** A tracker link of a backup work: the provider ID (`myanimelist`, `anilist`, `kitsu`) and the remote work. */
data class MihonWorkLink(
    val provider: String,
    val remoteId: String,
    val remoteUrl: String? = null,
    val remoteTitle: String = "",
    val state: MihonLinkState = MihonLinkState.PENDING,
)
