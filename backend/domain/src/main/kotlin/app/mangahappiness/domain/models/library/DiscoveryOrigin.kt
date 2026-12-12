package app.mangahappiness.domain.models.library

/** Whether new chapters were found by the scheduled check or by any other refresh. */
enum class DiscoveryOrigin {
    MANUAL,
    SCHEDULED,
}
