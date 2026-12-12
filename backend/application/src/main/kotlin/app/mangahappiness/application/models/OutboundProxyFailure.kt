package app.mangahappiness.application.models

class OutboundProxyFailure(
    val code: String,
) : IllegalArgumentException(code) {
    companion object {
        const val STALE_REVISION = "PROXY_STALE_REVISION"
        const val UNKNOWN_PROXY = "PROXY_UNKNOWN"
        const val INVALID_PROXY = "INVALID_PROXY"
        const val SOURCE_NOT_FOUND = "SOURCE_NOT_FOUND"
        const val SESSION_IDENTITY_PROXY_UNSUPPORTED = "SESSION_IDENTITY_PROXY_UNSUPPORTED"
        const val TEST_RATE_LIMITED = "PROXY_TEST_RATE_LIMITED"
    }
}
