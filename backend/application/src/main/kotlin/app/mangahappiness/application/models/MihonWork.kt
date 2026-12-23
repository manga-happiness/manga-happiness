package app.mangahappiness.application.models

/** One work of a Mihon backup: the upstream source ID (Tachiyomi `Long`), its URL and the personal data. */
data class MihonWork(
    val source: Long,
    val url: String,
    val title: String,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    val status: Int = 0,
    val thumbnailUrl: String? = null,
    val dateAdded: Long = 0,
    val favorite: Boolean = true,
    val chapters: List<MihonChapter> = emptyList(),
    /** Category `order` values, as Mihon references categories. */
    val categories: List<Long> = emptyList(),
    val tracking: List<MihonTracking> = emptyList(),
    val history: List<MihonHistory> = emptyList(),
    val mergedWorks: List<MihonWorkIdentity> = emptyList(),
    /** The name a person gave the work (Komikku and TachiyomiSY). */
    val customTitle: String? = null,
    /** The description a person gave the work (Komikku and TachiyomiSY). */
    val customDescription: String? = null,
    /** The other names of the work (Mihon). */
    val alternativeTitles: List<String> = emptyList(),
)
