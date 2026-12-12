package app.mangahappiness.application.models

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.source.SourceReference

/** A library work sent to `toUpstream`: its opaque reference, title and the chapters to convert. */
data class LocalWorkInput(
    val key: String,
    val manga: SourceReference,
    val title: String,
    val chapters: List<Chapter>,
)
