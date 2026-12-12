package app.mangahappiness.application.models

enum class ProxyTestStatus {
    OK,
    PROXY_UNREACHABLE,
    PROXY_AUTH_REJECTED,
    TUNNEL_REFUSED,
    TLS_ERROR,
    TIMEOUT,
}
