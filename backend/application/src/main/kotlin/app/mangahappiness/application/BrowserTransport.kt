package app.mangahappiness.application

interface BrowserPeer {
    fun send(bytes: ByteArray)

    fun close()
}

interface BrowserPipe : AutoCloseable {
    fun send(bytes: ByteArray)
}

interface BrowserTransport {
    val enabled: Boolean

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
