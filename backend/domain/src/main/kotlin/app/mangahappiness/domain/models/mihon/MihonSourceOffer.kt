package app.mangahappiness.domain.models.mihon

/** A repository offer of a source declaring a backup's upstream source ID, as the session keeps it. */
data class MihonSourceOffer(
    val offerId: String,
    val catalogRevision: Long,
    val repositoryId: String,
    val sourceId: String,
    val name: String,
    val version: String,
)
