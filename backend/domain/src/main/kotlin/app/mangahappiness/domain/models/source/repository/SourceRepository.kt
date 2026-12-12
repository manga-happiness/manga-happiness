package app.mangahappiness.domain.models.source.repository

data class SourceRepository(
    val id: String,
    val url: String,
    val createdAt: Long,
    val revision: Long = 1,
    val queryRevision: Long = 0,
    val catalogRevision: Long = 0,
    val lastAttemptAt: Long? = null,
    val lastSuccessAt: Long? = null,
    val errorCode: String? = null,
    val name: String? = null,
    val previousUrls: List<String> = emptyList(),
) {
    val status: RepositoryStatus
        get() =
            when {
                errorCode != null && lastSuccessAt != null -> RepositoryStatus.STALE
                errorCode != null -> RepositoryStatus.ERROR
                lastSuccessAt != null -> RepositoryStatus.CURRENT
                else -> RepositoryStatus.NEVER_QUERIED
            }
}
