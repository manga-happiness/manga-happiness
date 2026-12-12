package app.mangahappiness.application.models

import java.io.InputStream

/** One image of a CBZ written for delivery: its entry [name] and [open], which returns its bytes once. */
class ArchiveImage(
    val name: String,
    val open: () -> InputStream,
)
