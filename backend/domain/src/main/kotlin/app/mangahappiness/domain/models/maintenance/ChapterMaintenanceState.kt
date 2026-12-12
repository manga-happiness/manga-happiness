package app.mangahappiness.domain.models.maintenance

/**
 * The state of a chapter maintenance run. At most one run of any kind is [active] ([RUNNING] or
 * [CANCELLING]) at a time; [CANCELLED], [COMPLETED] and [FAILED] are final and never change again.
 */
enum class ChapterMaintenanceState {
    /** Processing its pending chapters, one at a time. */
    RUNNING,

    /** Cancellation was requested: no further chapter starts and the run ends as [CANCELLED]. */
    CANCELLING,

    /** Stopped by cancellation; chapters changed until then stay changed. */
    CANCELLED,

    /** Every chapter of the run was processed. */
    COMPLETED,

    /** Stopped by an unexpected error of the platform (not of a chapter). */
    FAILED,
    ;

    val active: Boolean get() = this == RUNNING || this == CANCELLING
}
