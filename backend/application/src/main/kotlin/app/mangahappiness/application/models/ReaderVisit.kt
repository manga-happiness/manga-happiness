package app.mangahappiness.application.models

/** One chapter visit in a reader tab, identified before its first request starts. */
data class ReaderVisit(
    val userId: String,
    val id: String,
) {
    val operationPrefix: String get() = "reader:$userId\u0000$id\u0000"
}
