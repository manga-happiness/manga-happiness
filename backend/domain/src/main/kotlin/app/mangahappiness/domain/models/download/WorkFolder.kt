package app.mangahappiness.domain.models.download

/**
 * The one folder of a work under `library/`, recorded on the server and never recomputed from the
 * source or the title of a download. Its [name] is chosen once, when the work first needs it, and never
 * changes: the id in it is what names the work. [series] is the work name it was made from, which
 * every chapter in it carries in its `ComicInfo.xml`, so other programs show one series.
 */
data class WorkFolder(
    val owner: WorkFolderOwner,
    val name: String,
    val series: String,
)
