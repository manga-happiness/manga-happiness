package app.mangahappiness.domain.models.mihon

/**
 * One work of the backup in a session, identified by its position [key]. [upstreamSource] is the
 * Tachiyomi source ID as text. The personal data ([categories], [chapters], [links]) is kept only
 * by personal sessions; the server import ignores it. [customization] is kept only by server sessions,
 * for the works they admit. [manual] tells a destination the user chose.
 */
data class MihonImportWork(
    val key: Int,
    val upstreamSource: String,
    val upstreamUrl: String,
    val title: String,
    val state: MihonWorkState,
    val reason: MihonPendingReason? = null,
    val target: MihonTarget? = null,
    val manual: Boolean = false,
    val categories: List<String> = emptyList(),
    val chapters: List<MihonWorkChapter> = emptyList(),
    val links: List<MihonWorkLink> = emptyList(),
    val result: MihonWorkResult? = null,
    val group: Int? = null,
    val customization: MihonCustomization? = null,
) {
    init {
        require(key >= 0 && upstreamSource.isNotBlank() && upstreamUrl.isNotBlank())
        require(state != MihonWorkState.MATCHED || target != null)
    }
}
