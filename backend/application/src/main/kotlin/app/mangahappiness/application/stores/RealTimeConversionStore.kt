package app.mangahappiness.application.stores

import app.mangahappiness.application.models.RealTimeConversionFailure
import app.mangahappiness.application.models.RealTimeConversionRuleEdit
import app.mangahappiness.application.models.RealTimeConversionSettings

/** The ordered real-time conversion rules and the limit of simultaneous conversions, under one revision. */
interface RealTimeConversionStore {
    /** The saved rules in order, the revision and the saved limit; an empty list at revision 0 and limit 2 at first. */
    fun settings(): RealTimeConversionSettings

    /**
     * Replaces the whole list with [rules], in their order, and the limit with [slots] (already
     * validated by the caller), when the revision is still [expectedRevision], and returns the saved
     * settings with the next revision. A rule keeps its id and its revision unless its content changes;
     * a rule absent from [rules] is removed. A stale revision is [RealTimeConversionFailure.STALE_REVISION]
     * and an id not saved, or repeated, is [RealTimeConversionFailure.UNKNOWN_RULE]; either changes nothing.
     * [convertOpdsArchives] null keeps the saved choice.
     */
    fun replace(
        expectedRevision: Long,
        rules: List<RealTimeConversionRuleEdit>,
        slots: Int,
        convertOpdsArchives: Boolean? = null,
    ): RealTimeConversionSettings
}
