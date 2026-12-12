package app.mangahappiness.application.models

/** Where the reinstallation of a referenced source stands. */
enum class RestoreSourceState {
    PENDING,
    INSTALLING,
    INSTALLED,
    FAILED,
}
