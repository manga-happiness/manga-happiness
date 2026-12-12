package app.mangahappiness.domain.models.mihon

/** Why a backup work has no destination yet, shown in the review and the report. */
enum class MihonPendingReason {
    /** No installed source declares the backup's upstream source ID. */
    NO_SOURCE,

    /** More than one installed source declares the same upstream source ID. */
    AMBIGUOUS_SOURCE,

    /** The source does not declare `upstreamIdentity`. */
    NO_CONVERSION,

    /** The source did not recognize the work URL. */
    NOT_RECOGNIZED,

    /** The conversion failed or is still waiting. */
    CONVERSION_FAILED,

    /** The converted work is not in the server catalog (personal import). */
    NOT_IN_CATALOG,

    /** The source could not find the converted work (server import). */
    NOT_FOUND,
}
