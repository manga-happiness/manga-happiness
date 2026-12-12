package app.mangahappiness.application

class QueueFailure(
    val code: String,
) : RuntimeException("Download queue: $code")
