package app.mangahappiness.application.models

import app.mangahappiness.domain.models.download.DownloadedChapter

/** What the adoption of one identified item did. */
sealed interface AdoptionOutcome {
    /** The chapter became a downloaded chapter of origin `IMPORTED`; [replaced] lists the downloaded chapters it replaced. */
    data class Imported(
        val downloaded: DownloadedChapter,
        val replaced: List<String> = emptyList(),
    ) : AdoptionOutcome

    /** Nothing changed: the chapter, or another of the same number, already has a valid download. */
    data class Skipped(
        val reason: String,
    ) : AdoptionOutcome

    /** The files failed validation or the output could not be recorded; existing downloads are intact. */
    data class Failed(
        val reason: String,
    ) : AdoptionOutcome
}
