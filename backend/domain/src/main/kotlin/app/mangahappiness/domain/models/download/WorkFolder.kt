package app.mangahappiness.domain.models.download

/**
 * The one folder of a work under `library/`, recorded on the server and never recomputed from the
 * source or the title of a download. [series] is the work name the folder was named from, which every
 * chapter in it carries in its `ComicInfo.xml`. [target] is a rename a person asked for that did not
 * finish yet; until then the folder keeps [name] and receives every new chapter.
 */
data class WorkFolder(
    val owner: WorkFolderOwner,
    val name: String,
    val series: String,
    val target: WorkFolderName? = null,
)
