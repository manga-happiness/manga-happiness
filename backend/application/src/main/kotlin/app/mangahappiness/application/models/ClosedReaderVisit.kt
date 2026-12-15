package app.mangahappiness.application.models

/** Online readings and suspended source operations removed when their visit closed. */
data class ClosedReaderVisit(
    val readingIds: List<String>,
    val pendingOperations: List<String>,
)
