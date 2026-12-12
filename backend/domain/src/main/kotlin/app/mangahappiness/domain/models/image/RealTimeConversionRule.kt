package app.mangahappiness.domain.models.image

/**
 * One rule of the ordered real-time conversion list: when [enabled], it covers the explicit
 * [consumers] (never "every consumer": the interface's "Todos" marks the ones that exist, so a consumer
 * added later stays uncovered) and the image origins of [origin], and serves their images by [target].
 * A rule without consumers is [RealTimeConversionRuleViolation.EMPTY_CONSUMERS].
 */
data class RealTimeConversionRule(
    val enabled: Boolean,
    val consumers: Set<ImageConsumer>,
    val origin: ImageOriginScope,
    val target: RealTimeConversionTarget,
) {
    init {
        if (consumers.isEmpty()) throw RealTimeConversionRuleViolation(RealTimeConversionRuleViolation.EMPTY_CONSUMERS)
    }

    /** True when this rule, enabled or not, names [consumer] and [origin]. */
    fun covers(
        consumer: ImageConsumer,
        origin: ImageOrigin,
    ): Boolean = consumer in consumers && this.origin.covers(origin)
}
