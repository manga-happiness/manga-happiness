package app.mangahappiness.application.models

data class ProxyTestResult(
    val status: ProxyTestStatus,
    val latencyMs: Long? = null,
)
