package app.mangahappiness.application.services

import app.mangahappiness.application.models.RealTimeConversionRuleEdit
import app.mangahappiness.application.models.RealTimeConversionSettings
import app.mangahappiness.application.models.RealTimeConversionView
import app.mangahappiness.application.stores.RealTimeConversionStore
import app.mangahappiness.domain.services.RealTimeConversionBusinessService

/**
 * Reads and replaces the ordered real-time conversion rules and the limit of simultaneous conversions,
 * for administrators. A save checks the limit against the [processors] available to the server, then
 * replaces rules and limit under the expected revision, then drops the snapshot of [conversion], so the
 * next image request uses the new rules and limit without a restart.
 */
class RealTimeConversionAdministration(
    private val store: RealTimeConversionStore,
    private val conversion: RealTimeImageConversion,
    private val processors: () -> Int = { Runtime.getRuntime().availableProcessors() },
) {
    fun settings(): RealTimeConversionView = view(store.settings())

    /**
     * Replaces the list with [rules], the limit with [slots] and, when given, [convertOpdsArchives] when
     * the revision is still [revision].
     * A limit out of range is a `RealTimeConversionRuleViolation` and a stale revision or unknown rule
     * id a `RealTimeConversionFailure`; either changes nothing.
     */
    fun replace(
        revision: Long,
        rules: List<RealTimeConversionRuleEdit>,
        slots: Int,
        convertOpdsArchives: Boolean? = null,
    ): RealTimeConversionView {
        RealTimeConversionBusinessService.checkSlots(slots, processors())
        val saved = store.replace(revision, rules, slots, convertOpdsArchives)
        conversion.invalidate()
        return view(saved)
    }

    private fun view(settings: RealTimeConversionSettings): RealTimeConversionView {
        val unused = RealTimeConversionBusinessService.unused(settings.rules.map { it.rule })
        return RealTimeConversionView(
            settings,
            settings.rules.filterIndexed { index, _ -> index in unused }.mapTo(mutableSetOf()) { it.id },
            RealTimeConversionBusinessService.maxSlots(processors()),
        )
    }
}
