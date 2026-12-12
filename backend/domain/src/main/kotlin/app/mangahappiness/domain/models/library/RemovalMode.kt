package app.mangahappiness.domain.models.library

/** Whether reading removes downloaded files: never, or once every listed user has read the chapter. */
enum class RemovalMode {
    DISABLED,
    USERS,
}
