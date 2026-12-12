package app.mangahappiness.domain.models.image

/**
 * A real-time conversion rule or its slot limit was rejected; [code] is a stable public error code the
 * interface translates. Encoding errors of a rule's target are [ImageEncodingRuleViolation].
 */
class RealTimeConversionRuleViolation(
    val code: String,
) : RuntimeException("Real-time conversion rule: $code") {
    companion object {
        /** A rule that covers no consumer. */
        const val EMPTY_CONSUMERS = "EMPTY_CONVERSION_CONSUMERS"

        /** A limit of simultaneous conversions below 1 or above the processors available to the server. */
        const val INVALID_SLOTS = "INVALID_CONVERSION_SLOTS"
    }
}
