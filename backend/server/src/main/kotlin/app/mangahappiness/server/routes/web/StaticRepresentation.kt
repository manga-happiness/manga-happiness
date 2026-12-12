package app.mangahappiness.server.routes.web

import java.io.InputStream

internal data class StaticRepresentation(
    val etag: String,
    val length: Long,
    val encoding: String?,
    val variesByEncoding: Boolean,
    val open: () -> InputStream,
)
