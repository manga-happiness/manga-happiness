package app.mangahappiness.application.models

/**
 * The bytes the files of every pending import take ([total]: drafts and the queue of every user)
 * and the part of them in the drafts of one user ([ownDrafts]).
 */
data class ImportPendingSpace(
    val total: Long,
    val ownDrafts: Long,
)
