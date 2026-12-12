package app.mangahappiness.domain.models.apikey

/**
 * How a key behaves in the OPDS catalog; it applies only while the key has the OPDS scope.
 * [recordProgress] records the stream pages as reading progress, [markReadOnDownload] completes a
 * chapter once its whole CBZ was sent, [titleState] prefixes chapter titles with the reading state,
 * [cbzMediaType] is announced for whole chapters and [automations] are what the reading may trigger,
 * kept even when the owner's role no longer allows them.
 */
data class OpdsKeyOptions(
    val recordProgress: Boolean = true,
    val markReadOnDownload: Boolean = false,
    val titleState: Boolean = true,
    val cbzMediaType: CbzMediaType = CbzMediaType.MODERN,
    val automations: Set<OpdsAutomation> = emptySet(),
) {
    init {
        if (automations.size > MAX_AUTOMATIONS) throw ReadingApiKeyRuleViolation(ReadingApiKeyRuleViolation.INVALID_AUTOMATION)
    }

    companion object {
        const val MAX_AUTOMATIONS = 16
    }
}
