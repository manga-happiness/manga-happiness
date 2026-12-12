package app.mangahappiness.application.models

import app.mangahappiness.domain.models.download.DownloadJob

data class ChapterMetadata(
    val series: String,
    val title: String,
    val number: String? = null,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    val status: String? = null,
    val language: String? = null,
) {
    companion object {
        fun fromJob(
            job: DownloadJob,
            language: String? = null,
        ): ChapterMetadata =
            ChapterMetadata(
                series = job.mangaTitle,
                title = job.chapterName,
                number = job.chapterNumber,
                description = job.mangaSnapshot?.description,
                genres = job.mangaSnapshot?.genres.orEmpty(),
                status = job.mangaSnapshot?.status,
                language = language,
            )
    }
}
