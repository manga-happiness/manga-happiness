package app.mangahappiness.application

interface BrowserPeer {
    fun send(bytes: ByteArray)

    fun close()
}

interface BrowserPipe : AutoCloseable {
    fun send(bytes: ByteArray)
}

interface BrowserTransport {
    /** Whether this intervention has a live remote display for the given session generation. */
    fun available(
        interventionId: String,
        sessionId: String,
        sessionGeneration: Long,
    ): Boolean

    /**
     * Connects [peer] to the remote browser of [interventionId], which must belong to [sessionId]
     * at [sessionGeneration]; throws [BrowserAccessFailure] otherwise.
     */
    fun connect(
        interventionId: String,
        sessionId: String,
        sessionGeneration: Long,
        peer: BrowserPeer,
    ): BrowserPipe
}

class BrowserAccessFailure(
    val code: String,
) : RuntimeException("Browser access: $code")
