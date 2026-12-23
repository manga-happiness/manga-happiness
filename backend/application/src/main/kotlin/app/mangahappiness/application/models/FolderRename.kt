package app.mangahappiness.application.models

/** What a folder rename found on the disk. */
enum class FolderRename {
    /** The folder has its new name, now or since an interrupted rename; its outputs went with it. */
    RENAMED,

    /** Neither name exists: nothing of the work is on the disk yet. */
    ABSENT,

    /** Both names exist with files: the outputs of the old one must be moved one by one. */
    BOTH,
}
