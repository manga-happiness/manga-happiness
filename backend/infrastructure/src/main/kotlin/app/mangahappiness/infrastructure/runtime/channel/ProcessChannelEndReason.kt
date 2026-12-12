package app.mangahappiness.infrastructure.runtime.channel

/** Why a channel, and with it the generation it carries, ended. */
enum class ProcessChannelEndReason {
    /** The backend closed the channel. */
    CLOSED,

    /** The child closed its stdout at a frame boundary (usually because it exited). */
    END_OF_STREAM,

    /** Bytes on stdout that are not a well-formed frame, including EOF in the middle of one. */
    TEXT_OUTSIDE_FRAMES,

    /** Reading stdout or writing stdin failed. */
    STREAM_FAILURE,
}
