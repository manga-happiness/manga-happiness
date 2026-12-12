package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.image.ImageOrigin
import app.mangahappiness.domain.models.image.RealTimeConversionRule
import app.mangahappiness.domain.models.image.RealTimeConversionRuleViolation

/** The only resolution of the real-time conversion rules and of their limit of simultaneous conversions. */
object RealTimeConversionBusinessService {
    /** The limit of a server that never saved one. */
    const val DEFAULT_SLOTS = 2

    const val MIN_SLOTS = 1

    /**
     * The rule that decides how an image of [origin] is served to [consumer]: the first enabled rule of
     * the ordered [rules] that covers both, or null to serve it as it is (an empty list never converts).
     */
    fun effective(
        rules: List<RealTimeConversionRule>,
        consumer: ImageConsumer,
        origin: ImageOrigin,
    ): RealTimeConversionRule? = rules.firstOrNull { it.enabled && it.covers(consumer, origin) }

    /**
     * The positions in [rules] of the enabled rules that are effective for no pair of consumer and
     * origin they cover, counting only the pairs that exist (the reading API never serves online
     * images): rules shadowed by the ones above them, or covering only pairs that never happen.
     */
    fun unused(rules: List<RealTimeConversionRule>): Set<Int> {
        val used =
            ImageConsumer.entries
                .flatMap { consumer -> consumer.origins.map { origin -> consumer to origin } }
                .mapNotNull { (consumer, origin) -> rules.indexOfFirst { it.enabled && it.covers(consumer, origin) }.takeIf { it >= 0 } }
                .toSet()
        return rules.indices.filter { rules[it].enabled && it !in used }.toSet()
    }

    /**
     * The largest limit of simultaneous conversions a server with [processors] available processors
     * accepts; the caller passes the JVM's `availableProcessors()`.
     */
    fun maxSlots(processors: Int): Int = maxOf(MIN_SLOTS, processors)

    /** [slots] when it is a limit from [MIN_SLOTS] to [maxSlots], else [RealTimeConversionRuleViolation.INVALID_SLOTS]. */
    fun checkSlots(
        slots: Int,
        processors: Int,
    ): Int {
        if (slots !in MIN_SLOTS..maxSlots(processors)) {
            throw RealTimeConversionRuleViolation(RealTimeConversionRuleViolation.INVALID_SLOTS)
        }
        return slots
    }

    /**
     * The limit in force for the saved [slots] on a server with [processors] available processors: a
     * saved limit above them (the default 2 on one processor, or a backup of a larger server) is held
     * to their number.
     */
    fun slotsInForce(
        slots: Int,
        processors: Int,
    ): Int = slots.coerceIn(MIN_SLOTS, maxSlots(processors))
}
