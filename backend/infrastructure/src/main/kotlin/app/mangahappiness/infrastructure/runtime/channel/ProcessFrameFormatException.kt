package app.mangahappiness.infrastructure.runtime.channel

import java.io.IOException

/** Bytes on the stream that are not a well-formed frame. The message never quotes those bytes. */
class ProcessFrameFormatException(
    reason: String,
) : IOException(reason)
