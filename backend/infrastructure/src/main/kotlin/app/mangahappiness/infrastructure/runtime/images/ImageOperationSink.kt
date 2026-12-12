package app.mangahappiness.infrastructure.runtime.images

/**
 * Destination of one image operation's `chunk` frames, fed by the channel reader thread. No
 * method ever waits on a consumer.
 */
interface ImageOperationSink {
    /** Takes ownership of [bytes] (one `chunk` payload); ignored once the sink has ended. */
    fun append(bytes: ByteArray)

    /** `stream-end`: no more bytes follow. */
    fun finish()

    /** The runner ended or failed the operation with [code]; partial bytes are discarded. */
    fun fail(code: String)
}
