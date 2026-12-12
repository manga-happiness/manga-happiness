package app.mangahappiness.domain.models.download

data class DownloadAdmissionPlan(
    val orderedSources: List<String>,
    val activeSources: Set<String>,
    val currentChapters: Map<String, DownloadJob>,
    val candidates: Map<String, DownloadJob>,
    val pageBudget: Int,
)
